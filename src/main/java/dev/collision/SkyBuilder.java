package dev.collision;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.block.data.type.Slab;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Copies the partner world's terrain, flipped upside-down, into the sky of a world.
 *
 * A request waits in a queue, loads its two chunks in the background (only a few at a time),
 * then changes blocks one column at a time within a per-tick time budget. Only blocks that
 * differ are changed, so refreshing an up-to-date chunk is cheap.
 */
final class SkyBuilder {

    /** BUILD: make the sky if it isn't there. REFRESH: bring an existing sky up to date. CLEAR: remove it. */
    enum Kind { BUILD, REFRESH, CLEAR }

    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_WAITING = 20_000;
    /** Seconds to wait for a chunk before trying again, so a lost load can't block the queue. */
    private static final int LOAD_TIMEOUT = 30;

    private static final class Job {
        final Pos pos;
        final World host;
        Kind kind;
        boolean urgent;
        boolean started;
        int attempts;
        Kind next;                    // asked for while this job was already running

        // Filled in once both chunks are loaded.
        ChunkSnapshot source;         // partner chunk (null for CLEAR)
        ChunkSnapshot current;        // this chunk before the job
        int sourceMinY;
        int[] sourceTop;              // highest real block per partner column
        int[] oldFloors;
        int[] newFloors;
        int oldTop;
        int mirror;
        int top;
        int col;                      // 0..255, one column per step

        Job(Pos pos, World host, Kind kind, boolean urgent) {
            this.pos = pos;
            this.host = host;
            this.kind = kind;
            this.urgent = urgent;
        }
    }

    private final CollisionPlugin plugin;
    private final Map<Pos, Job> jobs = new HashMap<>();
    private final Deque<Job> urgentQueue = new ArrayDeque<>();
    private final Deque<Job> queue = new ArrayDeque<>();
    private final Deque<Job> ready = new ArrayDeque<>();
    private final Set<Pos> failed = new HashSet<>();
    private final Set<Pos> built = new HashSet<>();
    private final Map<BlockData, Optional<BlockData>> converted = new HashMap<>();
    private int active;               // loading + ready
    private long chunksDone;
    private long blocksChanged;
    private long nanosUsed;
    private BukkitTask task;

    SkyBuilder(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 1L);
    }

    void stop() {
        if (task != null) task.cancel();
    }

    int waitingCount() { return jobs.size() - active; }
    int activeCount() { return active; }
    int failedCount() { return failed.size(); }
    long chunksDone() { return chunksDone; }
    long blocksChanged() { return blocksChanged; }
    double averageMs() { return chunksDone == 0 ? 0 : nanosUsed / 1e6 / chunksDone; }
    boolean hasFailed(Pos pos) { return failed.contains(pos); }

    /** Settings that change how blocks are converted may have changed. */
    void settingsChanged() {
        converted.clear();
        built.clear();
    }

    /** Refreshes that haven't happened yet, so they can be saved when the server stops. */
    Collection<Pos> unfinishedRefreshes() {
        Set<Pos> list = new HashSet<>();
        for (Job job : jobs.values()) {
            if (job.kind == Kind.REFRESH || job.next == Kind.REFRESH) list.add(job.pos);
        }
        return list;
    }

    // ------------------------------------------------------------------
    //  Requests
    // ------------------------------------------------------------------

    /** Is this chunk's sky finished, as far as we know without loading it? */
    boolean isBuilt(World host, int cx, int cz) {
        SkyMap.Sky sky = plugin.sky().get(host, cx, cz);
        if (sky != null) return upToDate(sky);
        return built.contains(Pos.of(host, cx, cz));
    }

    boolean isQueued(World host, int cx, int cz) {
        return jobs.containsKey(Pos.of(host, cx, cz));
    }

    private boolean upToDate(SkyMap.Sky sky) {
        Settings s = plugin.settings();
        return sky.state == SkyMap.BUILT && sky.mirror == s.mirror() && sky.top == s.skyTopY;
    }

    /**
     * Queue work for one chunk. Asking twice is fine: there is never more than one job per chunk.
     * Returns false if the queue is full or the world isn't part of the pair.
     */
    boolean request(World host, int cx, int cz, Kind kind, boolean urgent) {
        if (plugin.partnerOf(host) == null) return false;
        Pos pos = Pos.of(host, cx, cz);
        Job job = jobs.get(pos);
        if (kind == Kind.BUILD && job == null && isBuilt(host, cx, cz)) return true;
        failed.remove(pos);
        if (job != null && job.started) {
            Kind last = job.next != null ? job.next : job.kind;
            if (kind == Kind.REFRESH) {
                if (last != Kind.CLEAR) job.next = Kind.REFRESH;
            } else if (kind != last && !(kind == Kind.BUILD && last == Kind.REFRESH)) {
                job.next = kind;
            }
            return true;
        }
        if (job != null) {
            if (kind != Kind.REFRESH) job.kind = kind; // a refresh adds nothing to a waiting job
            if (urgent && !job.urgent) {
                job.urgent = true;
                urgentQueue.add(job); // its old place in the normal queue is skipped later
            }
            return true;
        }
        if (jobs.size() >= MAX_WAITING) return false;
        if (kind == Kind.BUILD) plugin.incursion().expectSky();
        job = new Job(pos, host, kind, urgent);
        jobs.put(pos, job);
        (urgent ? urgentQueue : queue).add(job);
        return true;
    }

    /** Finish work that a restart or crash interrupted, unless something is already queued here. */
    void resume(World host, int cx, int cz, SkyMap.Sky sky) {
        if (jobs.containsKey(Pos.of(host, cx, cz))) return;
        if (sky.state == SkyMap.BUILDING) request(host, cx, cz, Kind.BUILD, false);
        if (sky.state == SkyMap.CLEARING) request(host, cx, cz, Kind.CLEAR, false);
    }

    // ------------------------------------------------------------------
    //  Ticking
    // ------------------------------------------------------------------

    private void tick() {
        int limit = plugin.settings().maxConcurrentLoads;
        while (active < limit) {
            Job job = nextWaiting();
            if (job == null) break;
            load(job);
        }
        if (ready.isEmpty()) return;

        long start = System.nanoTime();
        long deadline = start + plugin.settings().msPerTick * 1_000_000L;
        while (!ready.isEmpty() && System.nanoTime() < deadline) {
            Job job = ready.peek();
            if (!job.host.isChunkLoaded(job.pos.cx(), job.pos.cz())) {
                // It unloaded while waiting its turn. Load it again instead of making the server wait
                // for it. (Chunk tickets would prevent this, but they made chunk loading stall in tests.)
                ready.poll();
                release(job);
                requeue(job);
                continue;
            }
            try {
                column(job);
                job.col++;
                if (job.col >= 256) {
                    ready.poll();
                    finish(job);
                }
            } catch (RuntimeException ex) {
                ready.remove(job);
                fail(job, ex);
            }
        }
        nanosUsed += System.nanoTime() - start;
    }

    private Job nextWaiting() {
        for (Deque<Job> q : List.of(urgentQueue, queue)) {
            Job job;
            while ((job = q.poll()) != null) {
                if (!job.started && jobs.get(job.pos) == job) return job;
            }
        }
        return null;
    }

    private void load(Job job) {
        World partner = plugin.partnerOf(job.host);
        job.started = true;
        active++;
        if (partner == null) {
            fail(job, new IllegalStateException("the other world isn't loaded"));
            return;
        }
        int cx = job.pos.cx();
        int cz = job.pos.cz();
        CompletableFuture<Chunk> host = job.host.getChunkAtAsync(cx, cz, true);
        CompletableFuture<Chunk> source = job.kind == Kind.CLEAR
                ? CompletableFuture.completedFuture(null) : partner.getChunkAtAsync(cx, cz, true);
        host.thenCombine(source, (h, p) -> new Chunk[]{h, p}).orTimeout(LOAD_TIMEOUT, TimeUnit.SECONDS)
                .whenComplete((chunks, error) -> plugin.onMain(() -> {
            if (error != null || chunks[0] == null || (chunks[1] == null && job.kind != Kind.CLEAR)) {
                fail(job, error);
                return;
            }
            try {
                prepare(job, chunks[0], chunks[1]);
            } catch (RuntimeException ex) {
                fail(job, ex);
            }
        }));
    }

    /** Both chunks are here: decide where the sky starts in every column, then queue the block work. */
    private void prepare(Job job, Chunk host, Chunk partner) {
        SkyMap map = plugin.sky();
        SkyMap.Sky old = map.read(host);
        if (job.kind == Kind.BUILD && old != null && upToDate(old)) {
            built.add(job.pos);
            done(job);
            return;
        }
        if (job.kind != Kind.BUILD && old == null) { // nothing to refresh or clear
            done(job);
            return;
        }

        Settings s = plugin.settings();
        job.mirror = s.mirror();
        job.top = Math.min(s.skyTopY, job.host.getMaxHeight() - 1);
        job.current = host.getChunkSnapshot(false, false, false);
        job.oldFloors = old == null ? filled(SkyMap.NONE) : old.floors;
        job.oldTop = old == null ? job.top : Math.min(old.top, job.host.getMaxHeight() - 1);
        job.newFloors = filled(SkyMap.NONE);

        if (job.kind != Kind.CLEAR) {
            World pw = partner.getWorld();
            SkyMap.Sky partnerSky = map.read(partner);
            job.source = partner.getChunkSnapshot(false, false, false);
            job.sourceMinY = Math.max(s.sliceBottomY, pw.getMinHeight());
            job.sourceTop = new int[256];
            for (int i = 0; i < 256; i++) {
                int partnerFloor = partnerSky == null ? SkyMap.NONE : partnerSky.floors[i];
                job.sourceTop[i] = highest(job.source, i, Math.min(partnerFloor, pw.getMaxHeight()) - 1,
                        job.sourceMinY, pw.getMinHeight(), false);
                // Real sky-water has run down out of the copy. It isn't ground, so look past it.
                boolean skipFluid = s.fluidMode == Settings.FluidMode.REAL && job.oldFloors[i] != SkyMap.NONE;
                int ground = highest(job.current, i, Math.min(job.oldFloors[i], job.host.getMaxHeight()) - 1,
                        job.host.getMinHeight(), job.host.getMinHeight(), skipFluid);
                // The copy hangs down as far as the other world's terrain reaches, but always
                // stays clear of real ground.
                int floor = Math.max(job.mirror - job.sourceTop[i], ground + 1 + s.groundGap);
                job.newFloors[i] = floor > job.top ? (ground + s.groundGap < job.top ? job.top : SkyMap.NONE) : floor;
            }
        }

        // Save the lowest floor of old and new first. If the server stops half way, every block
        // this job may have placed is still known to be a copy.
        int[] during = new int[256];
        for (int i = 0; i < 256; i++) during[i] = Math.min(job.oldFloors[i], job.newFloors[i]);
        map.write(host, new SkyMap.Sky(during, job.mirror, Math.max(job.top, job.oldTop),
                job.kind == Kind.CLEAR ? SkyMap.CLEARING : SkyMap.BUILDING));
        built.remove(job.pos);
        ready.add(job);
    }

    private static int[] filled(int value) {
        int[] a = new int[256];
        Arrays.fill(a, value);
        return a;
    }

    /** Highest block that isn't air from y=from down to y=to, or to-1 if there is none. */
    private static int highest(ChunkSnapshot snap, int col, int from, int to, int minHeight, boolean skipFluid) {
        int lx = col & 15;
        int lz = col >> 4;
        for (int y = from; y >= to; y--) {
            int section = (y - minHeight) >> 4;
            if (snap.isSectionEmpty(section)) {
                y = minHeight + (section << 4); // the loop steps to the section below
                continue;
            }
            Material type = snap.getBlockType(lx, y, lz);
            if (type.isAir() || (skipFluid && (type == Material.WATER || type == Material.LAVA))) continue;
            return y;
        }
        return to - 1;
    }

    /** Bring one column (1 x 1 blocks) of the sky to its new state, changing only what differs. */
    private void column(Job job) {
        int i = job.col;
        int lowest = Math.min(job.oldFloors[i], job.newFloors[i]);
        if (lowest == SkyMap.NONE) return;

        Settings s = plugin.settings();
        int lx = i & 15;
        int lz = i >> 4;
        int x = (job.pos.cx() << 4) + lx;
        int z = (job.pos.cz() << 4) + lz;

        for (int y = Math.max(job.top, job.oldTop); y >= lowest; y--) {
            BlockData want = y >= job.newFloors[i] && y <= job.top ? wanted(job, s, i, lx, y, lz) : null;
            Material have = job.current.getBlockType(lx, y, lz);
            if (want == null) {
                if (have.isAir()) continue;
                job.host.getBlockAt(x, y, z).setType(Material.AIR, false);
            } else {
                if (have == want.getMaterial() && job.current.getBlockData(lx, y, lz).equals(want)) continue;
                job.host.getBlockAt(x, y, z).setBlockData(want, false);
            }
            blocksChanged++;
        }
    }

    /** The block that belongs at this height of the sky, or null for air. */
    private BlockData wanted(Job job, Settings s, int col, int lx, int y, int lz) {
        if (y == job.top && s.cap != null) return s.capData;
        int sy = job.mirror - y;
        if (sy < job.sourceMinY || sy > job.sourceTop[col]) return null;
        Material type = job.source.getBlockType(lx, sy, lz);
        if (type.isAir()) return null;
        BlockData src = job.source.getBlockData(lx, sy, lz);
        return converted.computeIfAbsent(src, d -> Optional.ofNullable(convert(d, type, s))).orElse(null);
    }

    private void finish(Job job) {
        Chunk chunk = job.host.getChunkAt(job.pos.cx(), job.pos.cz());
        if (job.kind == Kind.CLEAR) {
            plugin.sky().remove(chunk);
        } else {
            plugin.sky().write(chunk, new SkyMap.Sky(job.newFloors, job.mirror, job.top, SkyMap.BUILT));
            built.add(job.pos);
        }
        chunksDone++;
        done(job);
    }

    private void done(Job job) {
        release(job);
        jobs.remove(job.pos);
        if (job.next != null) request(job.host, job.pos.cx(), job.pos.cz(), job.next, job.urgent);
    }

    private void release(Job job) {
        active--;
        job.source = null;
        job.current = null;
        job.col = 0;
    }

    /** Try again a little later. After three tries, give up and say so. */
    private void fail(Job job, Throwable error) {
        release(job);
        job.attempts++;
        String where = job.host.getName() + " chunk " + job.pos.cx() + ", " + job.pos.cz();
        if (job.attempts >= MAX_ATTEMPTS) {
            jobs.remove(job.pos);
            failed.add(job.pos);
            plugin.getLogger().log(Level.WARNING, "Gave up on the sky of " + where + " after "
                    + MAX_ATTEMPTS + " tries. Run /collision build near it to try again.", error);
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (jobs.get(job.pos) == job) requeue(job);
        }, 40L * job.attempts);
    }

    private void requeue(Job job) {
        job.started = false;
        (job.urgent ? urgentQueue : queue).add(job);
    }

    // ------------------------------------------------------------------
    //  Turning a block from the partner world into its upside-down version
    // ------------------------------------------------------------------

    /** Returns the block to place, or null to skip it. */
    private BlockData convert(BlockData src, Material type, Settings s) {
        boolean water = type == Material.WATER || type == Material.BUBBLE_COLUMN
                || type == Material.KELP || type == Material.KELP_PLANT
                || type == Material.SEAGRASS || type == Material.TALL_SEAGRASS;
        boolean lava = type == Material.LAVA;

        if (water || lava) {
            // Skip flowing fluid, only keep source blocks.
            if ((type == Material.WATER || lava) && src instanceof Levelled lv && lv.getLevel() != 0) {
                return null;
            }
            if (s.fluidMode == Settings.FluidMode.REAL) {
                return (lava ? Material.LAVA : Material.WATER).createBlockData();
            }
            return (lava ? s.lavaSub : s.waterSub).createBlockData();
        }

        // Outdoor lights become glowing blocks, so the other world looks lived in.
        String name = type.name();
        if ((name.endsWith("TORCH") && !name.startsWith("REDSTONE"))
                || name.endsWith("CAMPFIRE")
                || (name.endsWith("LANTERN") && type != Material.SEA_LANTERN && type != Material.JACK_O_LANTERN)) {
            return Material.SHROOMLIGHT.createBlockData();
        }

        // Grass can't survive upside-down; moss keeps the other world green.
        if (type == Material.GRASS_BLOCK) return Material.MOSS_BLOCK.createBlockData();

        // Plants, torches, rails, etc. would pop off when hanging upside-down.
        if (!type.isSolid()) return null;

        // Sand and gravel would fall out of the sky.
        if (type.hasGravity()) {
            return gravitySubstitute(type).createBlockData();
        }

        BlockData flipped = flipVertical(src.clone());
        if (flipped instanceof Leaves leaves) {
            leaves.setPersistent(true); // don't let upside-down leaves decay
        }
        if (flipped instanceof Waterlogged wl) {
            wl.setWaterlogged(false);
        }
        return flipped;
    }

    private static Material gravitySubstitute(Material m) {
        String n = m.name();
        if (n.endsWith("_CONCRETE_POWDER")) {
            Material concrete = Material.matchMaterial(n.replace("_POWDER", ""));
            if (concrete != null) return concrete;
        }
        if (n.equals("SAND") || n.equals("SUSPICIOUS_SAND")) return Material.SANDSTONE;
        if (n.equals("RED_SAND")) return Material.RED_SANDSTONE;
        if (n.equals("GRAVEL") || n.equals("SUSPICIOUS_GRAVEL")) return Material.ANDESITE;
        if (n.contains("ANVIL")) return Material.IRON_BLOCK;
        if (n.equals("DRAGON_EGG")) return Material.OBSIDIAN;
        return Material.COBBLESTONE;
    }

    /** Mirrors a block's state top-to-bottom (stairs, slabs, doors, dripstone, up/down facing blocks). */
    private static BlockData flipVertical(BlockData data) {
        try {
            if (data instanceof Bisected bisected) {
                bisected.setHalf(bisected.getHalf() == Bisected.Half.TOP
                        ? Bisected.Half.BOTTOM : Bisected.Half.TOP);
            }
            if (data instanceof Slab slab) {
                if (slab.getType() == Slab.Type.TOP) slab.setType(Slab.Type.BOTTOM);
                else if (slab.getType() == Slab.Type.BOTTOM) slab.setType(Slab.Type.TOP);
            }
            if (data instanceof Directional dir) {
                BlockFace f = dir.getFacing();
                if (f == BlockFace.UP && dir.getFaces().contains(BlockFace.DOWN)) {
                    dir.setFacing(BlockFace.DOWN);
                } else if (f == BlockFace.DOWN && dir.getFaces().contains(BlockFace.UP)) {
                    dir.setFacing(BlockFace.UP);
                }
            }
            // Dripstone and similar blocks that point up or down.
            String text = data.getAsString();
            if (text.contains("vertical_direction=up")) {
                return Bukkit.createBlockData(text.replace("vertical_direction=up", "vertical_direction=down"));
            }
            if (text.contains("vertical_direction=down")) {
                return Bukkit.createBlockData(text.replace("vertical_direction=down", "vertical_direction=up"));
            }
        } catch (IllegalArgumentException ignored) {
            // Some odd block state didn't accept the flip - keep it as is.
        }
        return data;
    }
}
