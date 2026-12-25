package dev.collision;

import org.bukkit.Location;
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

    /** How far to look sideways for a safe landing, in blocks. */
    private static final int SEARCH = 16;

    private final CollisionPlugin plugin;
    private final Map<UUID, Long> lastFlip = new HashMap<>();
    private final Set<UUID> inFlight = new HashSet<>();

    Flipper(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    void forget(Player player) {
        lastFlip.remove(player.getUniqueId());
    }

    /** Is the player's head pressed against the upside-down world? */
    boolean touchingSky(Player player, Location to) {
        World world = to.getWorld();
        SkyMap sky = plugin.sky();
        int by = (int) Math.floor(to.getY() + player.getHeight() + 0.2);
        if (by >= world.getMaxHeight()) return false;

        double r = player.getWidth() / 2.0;
        double[][] offsets = {{0, 0}, {r, r}, {r, -r}, {-r, r}, {-r, -r}};

        for (double[] o : offsets) {
            int bx = (int) Math.floor(to.getX() + o[0]);
            int bz = (int) Math.floor(to.getZ() + o[1]);
            // Only copied blocks count, not something the player built.
            if (sky.isCopy(world, bx, by, bz) && world.getBlockAt(bx, by, bz).getType().isSolid()) return true;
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

        plugin.ground().nearAsync(to, x, z, SEARCH, false).whenComplete((dest, error) -> {
            if (error != null || !player.isOnline()) {
                inFlight.remove(id);
                return;
            }
            if (dest == null) {
                inFlight.remove(id);
                player.sendMessage("Couldn't find solid ground on the other side.");
                return;
            }
            dest.setYaw(yaw);
            dest.setPitch(-pitch);
            doTeleport(player, dest, velocity);
        });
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
                plugin.onMain(() -> {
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
}
