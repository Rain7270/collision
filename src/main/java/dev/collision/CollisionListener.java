package dev.collision;

import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;

final class CollisionListener implements Listener {

    private final CollisionPlugin plugin;

    CollisionListener(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (plugin.partnerOf(event.getWorld()) == null) return;
        Chunk chunk = event.getChunk();
        SkyMap.Sky sky = plugin.sky().get(event.getWorld(), chunk.getX(), chunk.getZ());
        if (sky != null) plugin.builder().resume(event.getWorld(), chunk.getX(), chunk.getZ(), sky);
        if (plugin.autoBuild()) {
            plugin.builder().request(event.getWorld(), chunk.getX(), chunk.getZ(), SkyBuilder.Kind.BUILD, false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!event.hasChangedPosition()) return;
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.SPECTATOR || !plugin.incursion().touchToFlip()) return;

        Location to = event.getTo();
        if (plugin.flipper().touchingSky(player, to)) {
            plugin.flipper().flip(player, false);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        plugin.flipper().forget(event.getPlayer());
    }
}
