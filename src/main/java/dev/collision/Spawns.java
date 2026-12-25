package dev.collision;

import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/** Puts players on real ground in their own group's world: first join, respawn, and rejoining inside the sky. */
final class Spawns implements Listener {

    private static final int SEARCH = 24;

    private final CollisionPlugin plugin;
    private final NamespacedKey placed;

    Spawns(CollisionPlugin plugin) {
        this.plugin = plugin;
        this.placed = new NamespacedKey(plugin, "placed");
    }

    // ------------------------------------------------------------------
    //  Joining
    // ------------------------------------------------------------------

    /** Runs before the player enters a world, so nobody ever sees the wrong one. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onSpawnLocation(AsyncPlayerSpawnLocationEvent e) {
        String name = e.getConnection().getProfile().getName();
        if (name == null) return;
        try {
            CompletableFuture<Location> search = joinLocation(name, e.getSpawnLocation(), e.isNewPlayer());
            // On the server thread there is nothing to wait for, because waiting would block the search.
            Location fixed = Bukkit.isPrimaryThread() ? search.getNow(null) : search.get(20, TimeUnit.SECONDS);
            if (fixed != null) e.setSpawnLocation(fixed);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Couldn't check the spawn location of " + name + ".", ex);
        }
    }

    /** Where this player should appear instead, or null if the location is already fine. */
    private CompletableFuture<Location> joinLocation(String name, Location saved, boolean isNew) {
        World home = plugin.secrecy().home(name);
        if (home == null) return CompletableFuture.completedFuture(null);
        if (isNew) {
            Location spawn = home.getSpawnLocation();
            return plugin.ground().nearAsync(home, spawn.getX(), spawn.getZ(), SEARCH, true);
        }

        World world = saved.getWorld();
        if (world == null || plugin.partnerOf(world) == null) return CompletableFuture.completedFuture(null);
        // The event is over, so nobody can cross back by themselves.
        World target = plugin.incursion().sendsHome() ? home : world;
        return plugin.ground().load(world, saved.getX(), saved.getZ(), 0).thenCompose(ok -> {
            boolean inSky = plugin.sky().isCopy(world, saved.getBlockX(), saved.getBlockY() + 1, saved.getBlockZ());
            if (target == world && !inSky) return CompletableFuture.completedFuture(null);
            return plugin.ground().nearAsync(target, saved.getX(), saved.getZ(), SEARCH, true);
        });
    }

    /** A player who was moved to group B after they first joined still needs to get to their world once. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        World home = plugin.secrecy().home(p.getName());
        if (!plugin.secrecy().inB(p) || home == null || p.getPersistentDataContainer().has(placed)) return;
        if (p.getWorld().equals(home)) {
            markPlaced(p);
            return;
        }
        Location spawn = home.getSpawnLocation();
        plugin.ground().nearAsync(home, spawn.getX(), spawn.getZ(), SEARCH, true).thenAccept(ground -> {
            if (!p.isOnline()) return;
            p.teleportAsync(ground == null ? spawn : ground).thenAccept(ok -> {
                if (ok) plugin.onMain(() -> markPlaced(p));
            });
        });
    }

    private void markPlaced(Player p) {
        p.getPersistentDataContainer().set(placed, PersistentDataType.BYTE, (byte) 1);
    }

    // ------------------------------------------------------------------
    //  Respawning
    // ------------------------------------------------------------------

    /** No bed or anchor: respawn on real ground in your own group's world. */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        World home = plugin.secrecy().home(e.getPlayer().getName());
        if (e.isBedSpawn() || e.isAnchorSpawn() || home == null) return;
        // Keep the spot Minecraft picked if it is in the right world; only its height can be wrong.
        Location near = e.getRespawnLocation();
        if (!home.equals(near.getWorld())) near = home.getSpawnLocation();
        home.getChunkAt(near); // one chunk, which is needed right now anyway
        Location ground = plugin.ground().near(home, near.getX(), near.getZ(), SEARCH, true);
        if (ground == null) {
            plugin.getLogger().warning("No safe respawn spot near " + near.getBlockX() + ", " + near.getBlockZ()
                    + " in " + home.getName() + ". Using the world spawn as it is.");
            ground = home.getSpawnLocation();
        }
        e.setRespawnLocation(ground);
    }

    // ------------------------------------------------------------------
    //  New worlds
    // ------------------------------------------------------------------

    /** Is there already a folder for this world? The place moved in Minecraft 26.1, so look in both. */
    boolean worldFolderExists(String name) {
        if (new File(Bukkit.getWorldContainer(), name).exists()) return true;
        File main = Bukkit.getWorlds().get(0).getWorldFolder().getParentFile();
        return main != null && new File(main, name).exists();
    }

    /**
     * A brand new second world gets its spawn at the same X/Z as the first one. The sky shows the
     * other world at the same X/Z, so this puts the two groups above each other.
     */
    void alignNewWorld() {
        World a = Bukkit.getWorld(plugin.settings().worldA);
        World b = Bukkit.getWorld(plugin.settings().worldB);
        if (a == null || b == null) return;
        Location want = a.getSpawnLocation();

        // Skip over oceans by reading the biome map, which doesn't need any chunks.
        for (int r = 0; r <= 32; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = want.getBlockX() + dx * 16;
                    int z = want.getBlockZ() + dz * 16;
                    if (isWater(b.getComputedBiome(x, 64, z))) continue;
                    b.getChunkAt(x >> 4, z >> 4);
                    Location ground = plugin.ground().near(b, x + 0.5, z + 0.5, 8, true);
                    // Not in water, and not at the bottom of a hole.
                    if (ground == null || ground.getY() < b.getSeaLevel()
                            || b.getBlockAt(ground).getRelative(0, -1, 0).isLiquid()) continue;
                    b.setSpawnLocation(ground);
                    plugin.getLogger().info("Set the spawn of '" + b.getName() + "' to " + ground.getBlockX() + ", "
                            + ground.getBlockY() + ", " + ground.getBlockZ() + ", close to the spawn of '" + a.getName() + "'.");
                    return;
                }
            }
        }
    }

    private static boolean isWater(Biome biome) {
        String key = biome.getKey().getKey();
        return key.contains("ocean") || key.contains("river");
    }
}
