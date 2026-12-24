package dev.collision;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.World;
import org.bukkit.NamespacedKey;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Keeps the two worlds' players hidden from each other while "secrecy" is true. */
final class Secrecy implements Listener {

    private final CollisionPlugin plugin;

    Secrecy(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean on() {
        return plugin.getConfig().getBoolean("secrecy", true);
    }

    /** Group B is whoever is listed under "group-b" in config.yml. Everyone else is group A. */
    private boolean inB(Player p) {
        return plugin.getConfig().getStringList("group-b").stream()
                .anyMatch(name -> name.equalsIgnoreCase(p.getName()));
    }

    private boolean inNether(Player p) {
        return p.getWorld().getEnvironment() == World.Environment.NETHER;
    }

    /** The Nether is shared, so two players who are both there can see and chat with each other. */
    private boolean sameGroup(Player a, Player b) {
        return inB(a) == inB(b) || (inNether(a) && inNether(b));
    }

    private World worldB() {
        return Bukkit.getWorld(plugin.settings().worldB);
    }

    /** First time a group B player is seen, move them to their own Overworld. */
    private void sendToStart(Player p) {
        NamespacedKey key = new NamespacedKey(plugin, "placed");
        if (!inB(p) || worldB() == null || p.getPersistentDataContainer().has(key)) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && p.teleport(worldB().getSpawnLocation())) {
                p.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            }
        });
    }

    /** No bed or anchor: group B respawns in their own world. */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        if (!inB(e.getPlayer()) || e.isBedSpawn() || e.isAnchorSpawn() || worldB() == null) return;
        e.setRespawnLocation(worldB().getSpawnLocation());
    }

    /** Remember which Overworld a player left for the Nether, and send them back to that one. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent e) {
        Location to = e.getTo();
        if (to == null) return;
        Player p = e.getPlayer();
        NamespacedKey key = new NamespacedKey(plugin, "nether_from");
        World.Environment from = e.getFrom().getWorld().getEnvironment();

        if (from == World.Environment.NORMAL && to.getWorld().getEnvironment() == World.Environment.NETHER) {
            p.getPersistentDataContainer().set(key, PersistentDataType.STRING, e.getFrom().getWorld().getName());
        } else if (from == World.Environment.NETHER && to.getWorld().getEnvironment() == World.Environment.NORMAL) {
            String saved = p.getPersistentDataContainer().get(key, PersistentDataType.STRING);
            World back = saved == null ? null : Bukkit.getWorld(saved);
            if (back == null && inB(p)) back = worldB(); // no note yet: use their home world
            if (back == null) return;
            Location target = to.clone();
            target.setWorld(back);
            e.setTo(target);
        }
    }

    private void refresh(Player p) {
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.equals(p)) continue;
            if (!on() || sameGroup(p, other)) {
                p.showPlayer(plugin, other);
                other.showPlayer(plugin, p);
            } else {
                p.hidePlayer(plugin, other);
                other.hidePlayer(plugin, p);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent e) {
        if (on()) e.joinMessage(null);
        refresh(e.getPlayer());
        sendToStart(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent e) {
        if (on()) e.quitMessage(null);
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) {
        refresh(e.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        if (!on()) return;
        e.viewers().removeIf(v -> v instanceof Player p && !sameGroup(p, e.getPlayer()));
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        if (on()) e.deathMessage(null);
    }

    @EventHandler
    public void onAdvancement(PlayerAdvancementDoneEvent e) {
        if (on()) e.message(null);
    }

    @EventHandler(ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!on() || e.getPlayer().isOp()) return;
        String cmd = e.getMessage().toLowerCase().split(" ")[0];
        if (cmd.equals("/list") || cmd.equals("/minecraft:list")) {
            e.setCancelled(true);
            e.getPlayer().sendMessage("/list is turned off.");
        }
    }
}
