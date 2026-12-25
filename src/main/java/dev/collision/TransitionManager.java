package dev.collision;

import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.Bukkit;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Carries a player through the barrier: checks the other side, drops them above it, and softens the landing. */
final class TransitionManager implements Listener {

    /** What happened when a player tried to cross. */
    enum Result { STARTED, BUSY, TOO_SOON, NOT_READY }

    private static final int SEARCH = 16;
    /** How far above the ground a player appears when the ground is too high to use the barrier's height. */
    private static final int MIN_DROP = 4;

    private static final class Fall {
        int ticksLeft;
        int landedTicks;

        Fall(int ticksLeft) {
            this.ticksLeft = ticksLeft;
        }
    }

    private final CollisionPlugin plugin;
    private final NamespacedKey fallingKey;
    private final Set<UUID> inFlight = new HashSet<>();
    private final Map<UUID, Long> lastCross = new HashMap<>();
    private final Map<UUID, Fall> falling = new HashMap<>();

    TransitionManager(CollisionPlugin plugin) {
        this.plugin = plugin;
        this.fallingKey = new NamespacedKey(plugin, "falling");
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tickFalls, 1L, 1L);
    }

    /** Take the player to the other world at the same X/Z. */
    Result cross(Player player) {
        World from = player.getWorld();
        World to = plugin.partnerOf(from);
        UUID id = player.getUniqueId();
        if (to == null || inFlight.contains(id)) return Result.BUSY;
        Long last = lastCross.get(id);
        if (last != null && System.currentTimeMillis() - last < plugin.settings().transitionCooldownSeconds * 1000L) {
            return Result.TOO_SOON;
        }

        Location loc = player.getLocation();
        int cx = loc.getBlockX() >> 4;
        int cz = loc.getBlockZ() >> 4;
        boolean ready = plugin.builder().isBuilt(from, cx, cz) & plugin.builder().isBuilt(to, cx, cz);
        if (!ready) {
            plugin.builder().request(from, cx, cz, SkyBuilder.Kind.BUILD, true);
            plugin.builder().request(to, cx, cz, SkyBuilder.Kind.BUILD, true);
            return Result.NOT_READY;
        }
        move(player, to, plugin.settings().barrierY - 3);
        return Result.STARTED;
    }

    /** Send a player back to their own world, for example when the event is stopped. */
    void sendHome(Player player) {
        World home = plugin.secrecy().home(player.getName());
        if (home == null || home.equals(player.getWorld()) || plugin.partnerOf(player.getWorld()) == null) return;
        if (!inFlight.contains(player.getUniqueId())) move(player, home, Integer.MIN_VALUE);
    }

    private void move(Player player, World to, int wantedY) {
        UUID id = player.getUniqueId();
        inFlight.add(id);
        Location loc = player.getLocation();

        plugin.ground().nearAsync(to, loc.getX(), loc.getZ(), SEARCH, false).whenComplete((dest, error) -> {
            if (error != null || !player.isOnline() || player.isDead()) {
                inFlight.remove(id);
                return;
            }
            if (dest == null) {
                inFlight.remove(id);
                lastCross.put(id, System.currentTimeMillis());
                player.sendMessage("There is nowhere safe to land on the other side.");
                return;
            }
            dest.setY(arrivalY(to, dest, wantedY));
            dest.setYaw(loc.getYaw());
            dest.setPitch(-loc.getPitch());

            if (player.isInsideVehicle()) player.leaveVehicle();
            player.setGliding(false);
            protect(player);
            player.teleportAsync(dest).whenComplete((moved, failure) -> plugin.onMain(() -> {
                inFlight.remove(id);
                lastCross.put(id, System.currentTimeMillis());
                if (!player.isOnline()) return;
                if (failure != null || !Boolean.TRUE.equals(moved)) {
                    unprotect(player);
                    return;
                }
                player.setFallDistance(0f);
                player.setVelocity(new Vector(0, -0.1, 0));
                player.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 14, 0, false, false, false));
                player.playSound(dest, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.7f);
            }));
        });
    }

    /** Just under the barrier, but never inside the ground or the sky. */
    private double arrivalY(World to, Location ground, int wantedY) {
        int floor = plugin.sky().floor(to, ground.getBlockX(), ground.getBlockZ());
        int highest = Math.min(floor, to.getMaxHeight()) - 3;
        double lowest = ground.getY() + MIN_DROP;
        return Math.max(lowest, Math.min(wantedY, highest));
    }

    // ------------------------------------------------------------------
    //  Fall protection
    // ------------------------------------------------------------------

    /** No fall damage until this player lands, or time runs out. */
    void protect(Player player) {
        if (!plugin.settings().fallProtection) return;
        falling.put(player.getUniqueId(), new Fall(plugin.settings().protectionSeconds * 20));
        // Also noted on the player, in case they disconnect in mid-air.
        player.getPersistentDataContainer().set(fallingKey, PersistentDataType.BYTE, (byte) 1);
    }

    private void unprotect(Player player) {
        falling.remove(player.getUniqueId());
        player.getPersistentDataContainer().remove(fallingKey);
    }

    private void tickFalls() {
        for (Iterator<Map.Entry<UUID, Fall>> it = falling.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Fall> entry = it.next();
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null) {
                it.remove();
                continue;
            }
            if (inFlight.contains(entry.getKey())) continue; // hasn't arrived yet
            Fall fall = entry.getValue();
            boolean landed = ((Entity) player).isOnGround() || player.isInWater() || player.isClimbing();
            fall.landedTicks = landed ? fall.landedTicks + 1 : 0;
            // A few ticks of grace, so the damage of the landing itself is covered.
            if (--fall.ticksLeft <= 0 || fall.landedTicks > 5) {
                it.remove();
                player.getPersistentDataContainer().remove(fallingKey);
            }
        }
    }

    boolean isProtected(Player player) {
        return falling.containsKey(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL && e.getEntity() instanceof Player p && isProtected(p)) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (e.getPlayer().getPersistentDataContainer().has(fallingKey)) protect(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        inFlight.remove(id);
        falling.remove(id);
        lastCross.remove(id);
    }
}
