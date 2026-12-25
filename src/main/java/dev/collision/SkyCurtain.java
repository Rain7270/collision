package dev.collision;

import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.math.Position;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkUnloadEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * Hides an already built sky until the incursion reveals it. The blocks are real on the server;
 * each player is just told they are air right after the chunk is sent to them.
 * Nothing extra is saved: the chunk's sky data and the incursion phase survive restarts.
 */
final class SkyCurtain implements Listener {

    private final CollisionPlugin plugin;
    private final Map<Pos, Map<Position, BlockData>> cache = new HashMap<>();

    SkyCurtain(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSend(PlayerChunkLoadEvent e) {
        if (plugin.incursion().hidingSky()) hide(e.getPlayer(), e.getChunk());
    }

    @EventHandler
    public void onUnload(ChunkUnloadEvent e) {
        cache.remove(Pos.of(e.getChunk()));
    }

    void hide(Player player, Chunk chunk) {
        SkyMap.Sky sky = plugin.sky().get(chunk.getWorld(), chunk.getX(), chunk.getZ());
        if (sky == null) return;
        Map<Position, BlockData> air = cache.computeIfAbsent(Pos.of(chunk), k -> mask(chunk, sky));
        if (!air.isEmpty()) player.sendMultiBlockChange(air);
    }

    private Map<Position, BlockData> mask(Chunk chunk, SkyMap.Sky sky) {
        World world = chunk.getWorld();
        BlockData air = Material.AIR.createBlockData();
        Map<Position, BlockData> changes = new HashMap<>();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int floor = sky.floor(x, z);
                if (floor == SkyMap.NONE) continue;
                for (int y = floor; y <= sky.top && y < world.getMaxHeight(); y++) {
                    if (chunk.getBlock(x, y, z).getType().isAir()) continue;
                    changes.put(Position.block((chunk.getX() << 4) + x, y, (chunk.getZ() << 4) + z), air);
                }
            }
        }
        return changes;
    }

    /** Send every player the real chunks, with the sky in them. */
    @SuppressWarnings("deprecation")
    void reveal() {
        for (Pos pos : plugin.sky().loadedSkies()) {
            for (World world : plugin.pairWorlds()) {
                if (Pos.of(world, pos.cx(), pos.cz()).equals(pos)) world.refreshChunk(pos.cx(), pos.cz());
            }
        }
        cache.clear();
    }
}
