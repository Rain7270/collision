package dev.collision;

import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Knows which blocks are copied sky and which are real.
 *
 * Every column (one X/Z) of a chunk with a sky has a "floor": the lowest Y that belongs to the
 * copy. Everything from the floor up is copied sky, everything below it is the real world.
 * The floors are saved inside the chunk, so they always match the blocks saved with them.
 */
final class SkyMap implements Listener {

    /** Floor of a column that has no copied sky. */
    static final int NONE = Integer.MAX_VALUE;

    /** What the "sky_built" marker in a chunk can say. Version 1.0 only ever wrote BUILT. */
    static final byte BUILT = 1;
    static final byte BUILDING = 2;
    static final byte CLEARING = 3;
    /** A finished 1.0 sky. It is left alone on load, but the next build request completes it. */
    static final byte LEGACY = 4;

    /** The saved sky of one chunk. */
    static final class Sky {
        final int[] floors;
        final int mirror;
        final int top;
        final byte state;

        Sky(int[] floors, int mirror, int top, byte state) {
            this.floors = floors;
            this.mirror = mirror;
            this.top = top;
            this.state = state;
        }

        int floor(int x, int z) {
            return floors[((z & 15) << 4) | (x & 15)];
        }
    }

    private final CollisionPlugin plugin;
    private final NamespacedKey stateKey;
    private final NamespacedKey floorsKey;
    private final NamespacedKey layoutKey;
    private final Map<Pos, Sky> loaded = new HashMap<>();

    SkyMap(CollisionPlugin plugin) {
        this.plugin = plugin;
        this.stateKey = new NamespacedKey(plugin, "sky_built");
        this.floorsKey = new NamespacedKey(plugin, "sky_floors");
        this.layoutKey = new NamespacedKey(plugin, "sky_layout");
    }

    /** Pick up chunks that were loaded before the plugin was. */
    void start() {
        for (World world : plugin.pairWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) read(chunk);
        }
    }

    // ------------------------------------------------------------------
    //  Questions
    // ------------------------------------------------------------------

    /** The sky of a loaded chunk, or null if it has none (or isn't loaded). */
    Sky get(World world, int cx, int cz) {
        return loaded.get(Pos.of(world, cx, cz));
    }

    List<Pos> loadedSkies() {
        return new ArrayList<>(loaded.keySet());
    }

    /** Lowest copied Y in this column, or NONE. */
    int floor(World world, int x, int z) {
        Sky sky = get(world, x >> 4, z >> 4);
        return sky == null ? NONE : sky.floor(x, z);
    }

    boolean isCopy(World world, int x, int y, int z) {
        return y >= floor(world, x, z);
    }

    boolean isCopy(Block block) {
        return isCopy(block.getWorld(), block.getX(), block.getY(), block.getZ());
    }

    // ------------------------------------------------------------------
    //  Reading and writing the chunk's saved data
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.LOWEST)
    public void onLoad(ChunkLoadEvent event) {
        if (plugin.partnerOf(event.getWorld()) != null) read(event.getChunk());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onUnload(ChunkUnloadEvent event) {
        loaded.remove(Pos.of(event.getChunk()));
    }

    Sky read(Chunk chunk) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        Byte state = pdc.get(stateKey, PersistentDataType.BYTE);
        int[] floors = pdc.get(floorsKey, PersistentDataType.INTEGER_ARRAY);
        int[] layout = pdc.get(layoutKey, PersistentDataType.INTEGER_ARRAY);

        Sky sky = null;
        if (floors != null && floors.length == 256 && layout != null && layout.length == 2) {
            sky = new Sky(floors, layout[0], layout[1], state == null ? BUILDING : state);
        } else {
            sky = adopt(chunk, state != null);
        }
        if (sky != null) loaded.put(Pos.of(chunk), sky);
        else loaded.remove(Pos.of(chunk));
        return sky;
    }

    void write(Chunk chunk, Sky sky) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        pdc.set(stateKey, PersistentDataType.BYTE, sky.state);
        pdc.set(floorsKey, PersistentDataType.INTEGER_ARRAY, sky.floors);
        pdc.set(layoutKey, PersistentDataType.INTEGER_ARRAY, new int[]{sky.mirror, sky.top});
        loaded.put(Pos.of(chunk), sky);
    }

    void remove(Chunk chunk) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        pdc.remove(stateKey);
        pdc.remove(floorsKey);
        pdc.remove(layoutKey);
        loaded.remove(Pos.of(chunk));
    }

    /**
     * Work out the floors of a sky built by version 1.0, which didn't save them. It always built
     * from sky-min-y up. Where real ground already crossed that line, the unbroken blocks above it
     * are counted as real, so a mountain top is never deleted by mistake.
     */
    private Sky adopt(Chunk chunk, boolean marked) {
        Settings s = plugin.settings();
        World world = chunk.getWorld();
        if (s.skyTopY < world.getMinHeight() || s.skyTopY >= world.getMaxHeight()) return null;
        // An unfinished 1.0 chunk has no marker, but its first column already has the cap.
        if (!marked && (s.cap == null || chunk.getBlock(0, s.skyTopY, 0).getType() != s.cap)) return null;

        int[] floors = new int[256];
        Arrays.fill(floors, NONE);
        for (int i = 0; i < 256; i++) {
            int lx = i & 15;
            int lz = i >> 4;
            if (!marked && chunk.getBlock(lx, s.skyTopY, lz).getType() != s.cap) continue;
            int y = s.skyMinY;
            if (!air(chunk, lx, y - 1, lz)) {
                while (y <= s.skyTopY && !air(chunk, lx, y, lz)) y++;
            }
            floors[i] = y > s.skyTopY ? NONE : y;
        }
        // Not BUILT: the next build should fill in the parts version 1.0 cut off.
        Sky sky = new Sky(floors, s.mirror(), s.skyTopY, marked ? LEGACY : BUILDING);
        write(chunk, sky);
        return sky;
    }

    private static boolean air(Chunk chunk, int lx, int y, int lz) {
        Material type = chunk.getBlock(lx, y, lz).getType();
        return type.isAir();
    }
}
