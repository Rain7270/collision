package dev.collision;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Finds real ground. The copied sky is never counted, however low it hangs. */
final class Ground {

    static final int NONE = Integer.MIN_VALUE;

    private final CollisionPlugin plugin;

    Ground(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    /** Highest real block that holds a player up (or that they'd swim in). The chunk must be loaded. */
    int top(World world, int x, int z) {
        int start = Math.min(plugin.sky().floor(world, x, z), world.getMaxHeight()) - 1;
        for (int y = start; y >= world.getMinHeight(); y--) {
            Material t = world.getBlockAt(x, y, z).getType();
            if (t.isAir()) continue;
            if (t.isSolid() || t == Material.WATER || t == Material.LAVA || t == Material.POWDER_SNOW) return y;
        }
        return NONE;
    }

    /** Can a player stand (or swim) on top of this block without being hurt or stuck? */
    boolean safe(World world, int x, int y, int z, boolean strict) {
        Material m = world.getBlockAt(x, y, z).getType();
        if (m == Material.LAVA || m == Material.MAGMA_BLOCK || m == Material.CACTUS || m == Material.POWDER_SNOW
                || m == Material.CAMPFIRE || m == Material.SOUL_CAMPFIRE || m == Material.SWEET_BERRY_BUSH) {
            return false;
        }
        if (strict && (m == Material.WATER || Tag.LEAVES.isTagged(m))) return false;
        return room(world, x, y + 1, z) && room(world, x, y + 2, z);
    }

    /** Near the edge of a block, a player also sticks out over its neighbours. Is there room for that? */
    private boolean fits(World world, double x, int y, double z) {
        for (double dx : new double[]{-0.31, 0.31}) {
            for (double dz : new double[]{-0.31, 0.31}) {
                int bx = (int) Math.floor(x + dx);
                int bz = (int) Math.floor(z + dz);
                if (!world.isChunkLoaded(bx >> 4, bz >> 4)
                        || !room(world, bx, y + 1, bz) || !room(world, bx, y + 2, bz)) return false;
            }
        }
        return true;
    }

    private boolean room(World world, int x, int y, int z) {
        if (y >= world.getMaxHeight()) return true;
        if (plugin.sky().isCopy(world, x, y, z)) return false;
        Block b = world.getBlockAt(x, y, z);
        Material m = b.getType();
        return b.isPassable() && m != Material.LAVA && m != Material.FIRE && m != Material.SOUL_FIRE
                && m != Material.WITHER_ROSE && m != Material.POWDER_SNOW;
    }

    /**
     * Closest safe spot to x/z, looking only in chunks that are already loaded.
     * Strict means dry land; if there is none, water and treetops are accepted.
     */
    Location near(World world, double x, double z, int radius, boolean strict) {
        Location found = search(world, x, z, radius, strict);
        return found == null && strict ? search(world, x, z, radius, false) : found;
    }

    private Location search(World world, double x, double z, int radius, boolean strict) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        for (int r = 0; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int cx = bx + dx;
                    int cz = bz + dz;
                    if (!world.isChunkLoaded(cx >> 4, cz >> 4)) continue;
                    int y = top(world, cx, cz);
                    if (y == NONE || !safe(world, cx, y, cz, strict)) continue;
                    boolean exact = r == 0 && fits(world, x, y, z);
                    return new Location(world, exact ? x : cx + 0.5, y + 1.0, exact ? z : cz + 0.5);
                }
            }
        }
        return null;
    }

    /**
     * Loads the chunk at x/z and looks there first. Only if that fails are the chunks around it
     * loaded too. Completes on the server thread, with null if there is no safe spot at all.
     */
    CompletableFuture<Location> nearAsync(World world, double x, double z, int radius, boolean strict) {
        return load(world, x, z, 0).thenCompose(ok -> {
            Location found = search(world, x, z, radius, strict);
            if (found != null) return CompletableFuture.completedFuture(found);
            return load(world, x, z, radius).thenApply(all -> near(world, x, z, radius, strict));
        });
    }

    /** Loads every chunk within radius blocks of x/z. Completes on the server thread. */
    CompletableFuture<Void> load(World world, double x, double z, int radius) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        plugin.onMain(() -> {
            List<CompletableFuture<?>> loads = new ArrayList<>();
            int bx = (int) Math.floor(x);
            int bz = (int) Math.floor(z);
            for (int cx = (bx - radius) >> 4; cx <= (bx + radius) >> 4; cx++) {
                for (int cz = (bz - radius) >> 4; cz <= (bz + radius) >> 4; cz++) {
                    loads.add(world.getChunkAtAsync(cx, cz, true));
                }
            }
            CompletableFuture.allOf(loads.toArray(new CompletableFuture[0])).orTimeout(30, TimeUnit.SECONDS).whenComplete((v, error) -> {
                Runnable finish = () -> {
                    if (error != null) done.completeExceptionally(error);
                    else done.complete(null);
                };
                if (Bukkit.isPrimaryThread()) finish.run();
                else plugin.onMain(finish);
            });
        });
        return done;
    }
}
