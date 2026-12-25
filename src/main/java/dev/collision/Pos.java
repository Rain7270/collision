package dev.collision;

import org.bukkit.Chunk;
import org.bukkit.World;

import java.util.UUID;

/** One chunk in one world. */
record Pos(UUID world, int cx, int cz) {

    static Pos of(World world, int cx, int cz) {
        return new Pos(world.getUID(), cx, cz);
    }

    static Pos of(Chunk chunk) {
        return of(chunk.getWorld(), chunk.getX(), chunk.getZ());
    }
}
