package dev.collision;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.world.ChunkLoadEvent;

final class CollisionListener implements Listener {

    private final CollisionPlugin plugin;

    CollisionListener(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!plugin.settings().autoBuild) return;
        if (plugin.partnerOf(event.getWorld()) == null) return;
        plugin.builder().requestBuild(event.getChunk());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!event.hasChangedPosition()) return;

        Location to = event.getTo();
        // Cheap early exit: nowhere near the sky.
        if (to.getY() < plugin.settings().skyMinY - 4) return;

        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.SPECTATOR) return;

        if (plugin.flipper().touchingSky(player, to)) {
            plugin.flipper().flip(player, false);
        }
    }
}
