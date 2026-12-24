package dev.collision;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.block.data.type.PointedDripstone;
import org.bukkit.block.data.type.Slab;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * Copies the partner world's terrain, flipped upside-down, into the sky of a world.
 * Work is spread over many ticks so the server doesn't freeze.
 */
final class SkyBuilder {

    private enum Mode { BUILD, CLEAR }

    private static final class Job {
        final String key;
        final World host;
        final int cx;
        final int cz;
        final Mode mode;
        final ChunkSnapshot snap;     // partner chunk (BUILD only)
        final int partnerMinY;
        final int partnerMaxY;        // exclusive
        int col = 0;                  // 0..255, one column per step

        Job(String key, World host, int cx, int cz, Mode mode,
            ChunkSnapshot snap, int partnerMinY, int partnerMaxY) {
            this.key = key;
            this.host = host;
            this.cx = cx;
            this.cz = cz;
            this.mode = mode;
            this.snap = snap;
            this.partnerMinY = partnerMinY;
            this.partnerMaxY = partnerMaxY;
        }
    }

    private final CollisionPlugin plugin;
    private final NamespacedKey marker;
    private final Deque<Job> ready = new ArrayDeque<>();
    private final Set<String> pending = new HashSet<>();
    private BukkitTask task;

    SkyBuilder(CollisionPlugin plugin) {
        this.plugin = plugin;
        this.marker = new NamespacedKey(plugin, "sky_built");
    }

    void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 1L);
    }

    void stop() {
        if (task != null) task.cancel();
    }

    int pendingCount() { return pending.size(); }
    int queuedCount() { return ready.size(); }

    // ------------------------------------------------------------------
    //  Requests
    // ------------------------------------------------------------------

    /** Queue building the sky for this chunk (does nothing if it already has one). */
    void requestBuild(Chunk hostChunk) {
        World host = hostChunk.getWorld();
        World partner = plugin.partnerOf(host);
        if (partner == null) return;
        if (hostChunk.getPersistentDataContainer().has(marker, PersistentDataType.BYTE)) return;

        final int cx = hostChunk.getX();
        final int cz = hostChunk.getZ();
        final String key = "build:" + host.getName() + ":" + cx + ":" + cz;
        if (!pending.add(key)) return;

        partner.getChunkAtAsync(cx, cz, true).whenComplete((partnerChunk, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (error != null || partnerChunk == null) {
                        pending.remove(key);
                        return;
                    }
                    ChunkSnapshot snap = partnerChunk.getChunkSnapshot(false, false, false);
                    ready.add(new Job(key, host, cx, cz, Mode.BUILD, snap,
                            partner.getMinHeight(), partner.getMaxHeight()));
                }));
    }

    /** Queue removing the sky from this chunk. */
    void requestClear(Chunk hostChunk) {
        World host = hostChunk.getWorld();
        final int cx = hostChunk.getX();
        final int cz = hostChunk.getZ();
        final String key = "clear:" + host.getName() + ":" + cx + ":" + cz;
        if (!pending.add(key)) return;
        ready.add(new Job(key, host, cx, cz, Mode.CLEAR, null, 0, 0));
    }

    // ------------------------------------------------------------------
    //  Ticking
    // ------------------------------------------------------------------

    private void tick() {
        if (ready.isEmpty()) return;
        long deadline = System.nanoTime() + plugin.settings().msPerTick * 1_000_000L;

        while (!ready.isEmpty() && System.nanoTime() < deadline) {
            Job job = ready.peek();
            if (job.mode == Mode.BUILD) {
                buildColumn(job);
            } else {
                clearColumn(job);
            }
            job.col++;
            if (job.col >= 256) {
                ready.poll();
                finish(job);
            }
        }
    }

    private void finish(Job job) {
        Chunk chunk = job.host.getChunkAt(job.cx, job.cz);
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        if (job.mode == Mode.BUILD) {
            pdc.set(marker, PersistentDataType.BYTE, (byte) 1);
        } else {
            pdc.remove(marker);
        }
        pending.remove(job.key);
    }

    // ------------------------------------------------------------------
    //  Building / clearing one column (1 x 1 blocks, full height)
    // ------------------------------------------------------------------

    private void buildColumn(Job job) {
        Settings s = plugin.settings();
        World host = job.host;

        int lx = job.col & 15;
        int lz = job.col >> 4;
        int x = (job.cx << 4) + lx;
        int z = (job.cz << 4) + lz;

        int mirror = s.mirror();
        int yFrom = Math.max(s.sliceBottomY, job.partnerMinY);
        int yTo = Math.min(s.maxCopyY(), job.partnerMaxY - 1);

        for (int y = yFrom; y <= yTo; y++) {
            int hy = mirror - y;
            if (hy < host.getMinHeight() || hy >= host.getMaxHeight()) continue;

            Material type = job.snap.getBlockType(lx, y, lz);
            if (type.isAir()) continue;

            BlockData out = convert(job.snap.getBlockData(lx, y, lz), type, s);
            if (out == null) continue;

            host.getBlockAt(x, hy, z).setBlockData(out, false);
        }

        if (s.cap != null && s.skyTopY >= host.getMinHeight() && s.skyTopY < host.getMaxHeight()) {
            host.getBlockAt(x, s.skyTopY, z).setType(s.cap, false);
        }
    }

    private void clearColumn(Job job) {
        Settings s = plugin.settings();
        World host = job.host;

        int x = (job.cx << 4) + (job.col & 15);
        int z = (job.cz << 4) + (job.col >> 4);

        int yFrom = Math.max(s.skyMinY, host.getMinHeight());
        int yTo = Math.min(s.skyTopY, host.getMaxHeight() - 1);
        for (int y = yFrom; y <= yTo; y++) {
            Block block = host.getBlockAt(x, y, z);
            if (!block.getType().isAir()) {
                block.setType(Material.AIR, false);
            }
        }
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
            if (data instanceof PointedDripstone dripstone) {
                dripstone.setVerticalDirection(
                        dripstone.getVerticalDirection() == BlockFace.UP ? BlockFace.DOWN : BlockFace.UP);
            }
        } catch (IllegalArgumentException ignored) {
            // Some odd block state didn't accept the flip - keep it as is.
        }
        return data;
    }
}
