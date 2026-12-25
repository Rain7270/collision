package dev.collision;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.StructureGrowEvent;

import java.util.List;

/** The copied sky is only a picture of the other world. Nothing may change it or be taken from it. */
final class SkyGuard implements Listener {

    private final CollisionPlugin plugin;

    SkyGuard(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean copy(Block block) {
        return plugin.sky().isCopy(block);
    }

    private void protect(Block block, Cancellable event) {
        if (copy(block)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        protect(e.getBlock(), e);
        if (e instanceof BlockMultiPlaceEvent multi
                && multi.getReplacedBlockStates().stream().anyMatch(s -> copy(s.getBlock()))) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent e) {
        Block block = e.getClickedBlock();
        // Blocks may still be placed against the sky from below, so only the block itself is off limits.
        if (block != null && copy(block)) e.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::copy); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::copy); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent e) {
        protect(e.getBlock().getRelative(e.getDirection()), e);
        piston(e.getBlocks(), e.getDirection(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent e) { piston(e.getBlocks(), e.getDirection(), e); }

    private void piston(List<Block> moved, BlockFace direction, Cancellable event) {
        for (Block b : moved) {
            protect(b, event);
            protect(b.getRelative(direction), event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (plugin.settings().fluidMode == Settings.FluidMode.SOLID) {
            protect(e.getBlock(), e);
            protect(e.getToBlock(), e);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) { protect(e.getBlock(), e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDecay(LeavesDecayEvent e) { protect(e.getBlock(), e); }

    /** A tree may grow up to the sky, but not into it. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onTree(StructureGrowEvent e) { e.getBlocks().removeIf(s -> copy(s.getBlock())); }

    /** The caves of the copy are dark, so monsters would fill them and rain down. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        if (e.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL && copy(e.getLocation().getBlock())) {
            e.setCancelled(true);
        }
    }
}
