package dev.collision;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.util.Vector;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * The flat purple barrier between the worlds.
 * What players see (particles) and what decides a crossing (their position) are separate.
 */
final class BarrierManager implements Listener {

    private static final Particle.DustOptions PURPLE = new Particle.DustOptions(Color.fromRGB(160, 32, 240), 4f);
    /** Only players this close to the barrier's height are sent particles. */
    private static final int VISIBLE = 128;

    private final CollisionPlugin plugin;
    /** Players who are above the barrier in their own world, so they already "were there". */
    private final Set<UUID> above = new HashSet<>();
    private boolean active;

    BarrierManager(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::watch, 1L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::draw, 10L, 10L);
    }

    boolean isActive() { return active; }

    void setActive(boolean on) {
        active = on && plugin.settings().barrierEnabled;
        above.clear();
        if (active) Bukkit.getOnlinePlayers().forEach(this::noteSide);
    }

    private static double middle(Location loc) {
        return loc.getY() + 0.9;
    }

    private void noteSide(Player player) {
        noteSide(player, player.getLocation());
    }

    private void noteSide(Player player, Location loc) {
        if (middle(loc) >= plugin.settings().barrierY) above.add(player.getUniqueId());
        else above.remove(player.getUniqueId());
    }

    // ------------------------------------------------------------------
    //  Crossing
    // ------------------------------------------------------------------

    /** Checked every tick rather than on movement, so elytra, pearls and mounts can't slip past. */
    private void watch() {
        if (!active) return;
        int height = plugin.settings().barrierY;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (plugin.partnerOf(player.getWorld()) == null || player.isDead()
                    || player.getGameMode() == GameMode.SPECTATOR) continue;
            Location loc = player.getLocation();
            if (middle(loc) < height) {
                above.remove(player.getUniqueId());
                continue;
            }
            if (above.contains(player.getUniqueId())) continue;
            switch (plugin.transitions().cross(player)) {
                case NOT_READY -> {
                    player.sendActionBar(Component.text("The barrier is still sealed here.", NamedTextColor.LIGHT_PURPLE));
                    hold(player, loc, height);
                }
                case TOO_SOON -> hold(player, loc, height); // just crossed: no bouncing back and forth
                default -> { }
            }
        }
    }

    /** Not now. Keep the player under the barrier. */
    private void hold(Player player, Location loc, int height) {
        Location below = loc.clone();
        below.setY(height - 2.5);
        if (player.isInsideVehicle()) player.leaveVehicle();
        player.setGliding(false);
        player.setFallDistance(0f);
        if (below.getBlock().isPassable() && below.clone().add(0, 1, 0).getBlock().isPassable()) player.teleport(below);
        player.setVelocity(new Vector(0, -0.4, 0));
        plugin.transitions().protect(player); // the plugin pushed them down, so the fall shouldn't hurt
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) {
        noteSide(e.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        noteSide(e.getPlayer(), e.getRespawnLocation());
    }

    /** An admin's /tp or another plugin may put someone above the barrier on purpose. Pearls count as crossing. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        switch (e.getCause()) {
            case COMMAND, PLUGIN, SPECTATE -> noteSide(e.getPlayer(), e.getTo());
            default -> { }
        }
    }

    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent e) {
        noteSide(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        above.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------
    //  Looks
    // ------------------------------------------------------------------

    /** Three packets per player twice a second: each scatters particles across a patch around them. */
    private void draw() {
        if (!active || plugin.settings().barrierVisual == Settings.BarrierVisual.NONE) return;
        int height = plugin.settings().barrierY;
        for (Player player : Bukkit.getOnlinePlayers()) {
            Location loc = player.getLocation();
            double distance = Math.abs(loc.getY() - height);
            if (plugin.partnerOf(player.getWorld()) == null || distance > VISIBLE) continue;
            Location centre = new Location(player.getWorld(), loc.getX(), height, loc.getZ());
            // The last argument shows them beyond the usual 32 blocks.
            player.spawnParticle(Particle.DUST, centre, 60, 5, 0, 5, 0, PURPLE, true);
            player.spawnParticle(Particle.DUST, centre, 80, 14, 0, 14, 0, PURPLE, true);
            player.spawnParticle(Particle.DUST, centre, 60, 26, 0, 26, 0, PURPLE, true);
        }
    }
}
