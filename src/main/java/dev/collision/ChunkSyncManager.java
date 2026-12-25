package dev.collision;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Keeps the sky up to date. A change in one world marks its chunk as dirty; once things settle,
 * the copy in the other world is refreshed. The plugin's own block changes don't raise these
 * events, and changes inside a copied sky are ignored, so an update can never cause another one.
 */
final class ChunkSyncManager implements Listener {

    private static final int MAX_STALE = 50_000;

    private static final class Dirty {
        final long first;
        long last;

        Dirty(long now) {
            first = now;
            last = now;
        }
    }

    private final CollisionPlugin plugin;
    private final File file;
    /** Changed chunks, by their own world. */
    private final Map<Pos, Dirty> dirty = new HashMap<>();
    /** Skies that are out of date but not loaded. They are refreshed when they next load. */
    private final Set<Pos> stale = new HashSet<>();
    private boolean staleChanged;
    /** Skies still to be compared in this round of the slow check. */
    private final Deque<Pos> round = new ArrayDeque<>();
    private long nextRound;
    private double pace;
    private double credit;
    private long seconds;

    ChunkSyncManager(CollisionPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "outdated-chunks.yml");
    }

    void start() {
        for (String line : YamlConfiguration.loadConfiguration(file).getStringList("chunks")) {
            String[] part = line.split(" ");
            try {
                stale.add(new Pos(UUID.fromString(part[0]), Integer.parseInt(part[1]), Integer.parseInt(part[2])));
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Skipped a bad line in " + file.getName() + ": " + line);
            }
        }
        for (Pos pos : List.copyOf(stale)) {
            World world = Bukkit.getWorld(pos.world());
            if (world != null && world.isChunkLoaded(pos.cx(), pos.cz())) refresh(world, pos);
        }
        nextRound = plugin.settings().syncCheckMinutes * 60L;
        Bukkit.getScheduler().runTaskTimer(plugin, this::flush, 20L, 20L);
    }

    void stop() {
        // Nothing may get lost: whatever was still waiting is refreshed after the restart.
        for (Pos pos : dirty.keySet()) {
            World partner = partner(pos);
            if (partner != null) markStale(new Pos(partner.getUID(), pos.cx(), pos.cz()));
        }
        for (Pos pos : plugin.builder().unfinishedRefreshes()) markStale(pos);
        save();
    }

    int dirtyCount() { return dirty.size(); }
    int staleCount() { return stale.size(); }

    private World partner(Pos pos) {
        World world = Bukkit.getWorld(pos.world());
        return world == null ? null : plugin.partnerOf(world);
    }

    // ------------------------------------------------------------------
    //  From change to refresh
    // ------------------------------------------------------------------

    private void changed(Block block) {
        if (!plugin.settings().syncEnabled || block.getY() < plugin.settings().sliceBottomY) return;
        if (plugin.partnerOf(block.getWorld()) == null || plugin.sky().isCopy(block)) return;
        long now = System.currentTimeMillis();
        dirty.computeIfAbsent(Pos.of(block.getWorld(), block.getX() >> 4, block.getZ() >> 4), p -> new Dirty(now)).last = now;
    }

    private void flush() {
        // A live update would show pieces of the hidden sky. Changes wait until the reveal.
        if (plugin.incursion().hidingSky()) return;
        seconds++;
        long now = System.currentTimeMillis();
        long delay = plugin.settings().syncDelaySeconds * 1000L;
        for (Iterator<Map.Entry<Pos, Dirty>> it = dirty.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Pos, Dirty> entry = it.next();
            Dirty d = entry.getValue();
            // Wait for a quiet moment, but not forever: a running machine never goes quiet.
            if (now - d.last < delay && now - d.first < delay * 4) continue;
            it.remove();
            Pos pos = entry.getKey();
            World host = partner(pos);
            if (host == null) continue;
            Pos target = new Pos(host.getUID(), pos.cx(), pos.cz());
            if (!host.isChunkLoaded(pos.cx(), pos.cz())) {
                if (plugin.incursion().skyExpected()) markStale(target);
            } else if (plugin.sky().get(host, pos.cx(), pos.cz()) != null) {
                refresh(host, target);
            }
        }
        int minutes = plugin.settings().syncCheckMinutes;
        if (plugin.settings().syncEnabled && minutes > 0) check(minutes);
        if (seconds % 60 == 0) save();
    }

    private void refresh(World host, Pos pos) {
        if (plugin.builder().request(host, pos.cx(), pos.cz(), SkyBuilder.Kind.REFRESH, false)) {
            staleChanged |= stale.remove(pos);
        } else {
            markStale(pos);
        }
    }

    private void markStale(Pos pos) {
        if (stale.size() < MAX_STALE) staleChanged |= stale.add(pos);
    }

    /**
     * Compare every loaded sky with the real thing once per interval, spread out evenly:
     * never more than two chunks a second.
     */
    private void check(int minutes) {
        if (round.isEmpty()) {
            if (seconds < nextRound) return;
            nextRound = seconds + minutes * 60L;
            round.addAll(plugin.sky().loadedSkies());
            pace = Math.max(0.5, Math.min(2, round.size() / (minutes * 60.0)));
        }
        credit = Math.min(2, credit + pace);
        while (credit >= 1 && !round.isEmpty()) {
            credit--;
            Pos pos = round.poll();
            World host = Bukkit.getWorld(pos.world());
            if (host != null && plugin.sky().get(host, pos.cx(), pos.cz()) != null) {
                plugin.builder().request(host, pos.cx(), pos.cz(), SkyBuilder.Kind.REFRESH, false);
            }
        }
    }

    @EventHandler
    public void onLoad(ChunkLoadEvent e) {
        if (plugin.incursion().hidingSky()) return;   // stays marked stale until later
        if (stale.isEmpty()) return;
        Pos pos = Pos.of(e.getChunk());
        if (!stale.contains(pos)) return;
        if (plugin.sky().get(e.getWorld(), pos.cx(), pos.cz()) == null) staleChanged |= stale.remove(pos);
        else refresh(e.getWorld(), pos);
    }

    private void save() {
        if (!staleChanged) return;
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("chunks", stale.stream().map(p -> p.world() + " " + p.cx() + " " + p.cz()).toList());
        try {
            yaml.save(file);
            staleChanged = false;
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Couldn't save " + file.getName() + ".", ex);
        }
    }

    // ------------------------------------------------------------------
    //  What counts as a change
    // ------------------------------------------------------------------

    private void changedAll(List<Block> blocks) { blocks.forEach(this::changed); }

    private void changedStates(List<BlockState> states) { states.forEach(s -> changed(s.getBlock())); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        changed(e.getBlock());
        if (e instanceof BlockMultiPlaceEvent multi) changedStates(multi.getReplacedBlockStates());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) { changedAll(e.blockList()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) { changedAll(e.blockList()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent e) {
        changed(e.getBlock().getRelative(e.getDirection()));
        for (Block b : e.getBlocks()) {
            changed(b);
            changed(b.getRelative(e.getDirection()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent e) {
        changed(e.getBlock());
        changed(e.getBlock().getRelative(e.getDirection().getOppositeFace()));
        for (Block b : e.getBlocks()) {
            changed(b);
            changed(b.getRelative(e.getDirection()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) { changed(e.getToBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSponge(SpongeAbsorbEvent e) { changedStates(e.getBlocks()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDecay(LeavesDecayEvent e) { changed(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTree(StructureGrowEvent e) { changedStates(e.getBlocks()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent e) { changedStates(e.getBlocks()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPortal(PortalCreateEvent e) { changedStates(e.getBlocks()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) { changed(e.getBlock()); }
}
