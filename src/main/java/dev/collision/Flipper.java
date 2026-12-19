package dev.collision;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Detects a player touching the upside-down world and "flips" them into the real one.
 *
 * The sky terrain is an exact vertical mirror of the other world, so standing on the
 * mirrored ground of world B and standing under its upside-down copy in world A are the
 * same place seen from opposite sides. Flipping = move to the same X/Z on the real
 * surface of the other world and negate the pitch.
 */
final class Flipper {

    private final CollisionPlugin plugin;
    private final Map<UUID, Long> lastFlip = new HashMap<>();
    private final Set<UUID> inFlight = new HashSet<>();

    Flipper(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    /** Is the player's head pressed against the upside-down world? */
    boolean touchingSky(Player player, Location to) {
        World world = to.getWorld();
        World partner = plugin.partnerOf(world);
        if (partner == null) return false;

        Settings s = plugin.settings();
        int by = (int) Math.floor(to.getY() + player.getHeight() + 0.2);
        if (by < s.skyMinY || by > s.skyTopY || by >= world.getMaxHeight()) return false;

        int py = s.mirror() - by; // matching block in the partner world
        if (py < partner.getMinHeight() || py >= partner.getMaxHeight()) return false;

        double r = player.getWidth() / 2.0;
        double[][] offsets = {{0, 0}, {r, r}, {r, -r}, {-r, r}, {-r, -r}};

        for (double[] o : offsets) {
            int bx = (int) Math.floor(to.getX() + o[0]);
            int bz = (int) Math.floor(to.getZ() + o[1]);
            if (!world.isChunkLoaded(bx >> 4, bz >> 4)) continue;
            if (!world.getBlockAt(bx, by, bz).getType().isSolid()) continue;

            // Make sure it's really the copied terrain and not something the player built.
            if (!partner.isChunkLoaded(bx >> 4, bz >> 4)) continue;
            if (partner.getBlockAt(bx, py, bz).getType().isAir()) continue;
            return true;
        }
        return false;
    }

    void flip(Player player, boolean force) {
        World from = player.getWorld();
        World to = plugin.partnerOf(from);
        if (to == null) return;

        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        if (!force) {
            Long last = lastFlip.get(id);
            if (last != null && now - last < plugin.settings().flipCooldownMs) return;
        }
        if (!inFlight.add(id)) return;
        lastFlip.put(id, now);

        Location loc = player.getLocation();
        final double x = loc.getX();
        final double z = loc.getZ();
        final float yaw = loc.getYaw();
        final float pitch = loc.getPitch();
        final Vector velocity = player.getVelocity();

        to.getChunkAtAsync(((int) Math.floor(x)) >> 4, ((int) Math.floor(z)) >> 4, true)
                .whenComplete((chunk, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    if (error != null || !player.isOnline()) {
                        inFlight.remove(id);
                        return;
                    }
                    Location dest = findLanding(to, x, z, yaw, -pitch);
                    if (dest == null) {
                        inFlight.remove(id);
                        player.sendMessage("Couldn't find solid ground on the other side.");
                        return;
                    }
                    doTeleport(player, dest, velocity);
                }));
    }

    private void doTeleport(Player player, Location dest, Vector oldVelocity) {
        UUID id = player.getUniqueId();
        Settings s = plugin.settings();

        if (s.flipEffects) {
            player.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 14, 0, false, false, false));
            player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.5f);
        }
        player.setGliding(false);

        player.teleportAsync(dest).whenComplete((ok, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    inFlight.remove(id);
                    if (player.isOnline()) {
                        player.setFallDistance(0f);
                        player.setVelocity(new Vector(oldVelocity.getX() * 0.5, 0, oldVelocity.getZ() * 0.5));
                        if (s.flipEffects) {
                            player.playSound(dest, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 1.2f);
                        }
                    }
                }));
    }

    /** Real ground at this X/Z in the other world, nudged sideways if it's lava or similar. */
    private Location findLanding(World world, double x, double z, float yaw, float pitch) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);

        for (int r = 0; r <= 16; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int cx = bx + dx;
                    int cz = bz + dz;
                    int y = surfaceY(world, cx, cz);
                    if (y == Integer.MIN_VALUE) continue;
                    if (!isSafe(world.getBlockAt(cx, y, cz).getType())) continue;

                    double lx = (r == 0) ? x : cx + 0.5;
                    double lz = (r == 0) ? z : cz + 0.5;
                    return new Location(world, lx, y + 1.0, lz, yaw, pitch);
                }
            }
        }
        return null;
    }

    /** Highest solid or liquid block below the sky region (ignores the upside-down copy). */
    private int surfaceY(World world, int x, int z) {
        int start = Math.min(plugin.settings().skyMinY - 1, world.getMaxHeight() - 1);
        for (int y = start; y >= world.getMinHeight(); y--) {
            Material t = world.getBlockAt(x, y, z).getType();
            if (t.isSolid() || t == Material.WATER || t == Material.LAVA) return y;
        }
        return Integer.MIN_VALUE;
    }

    private static boolean isSafe(Material m) {
        return m != Material.LAVA && m != Material.MAGMA_BLOCK && m != Material.CACTUS
                && m != Material.CAMPFIRE && m != Material.SOUL_CAMPFIRE
                && m != Material.FIRE && m != Material.SOUL_FIRE;
    }
}
