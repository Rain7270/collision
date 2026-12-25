package dev.collision;

import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Keeps the two groups hidden from each other while "secrecy" is true.
 * The incursion reveals them to each other by calling {@link #refreshAll()} after its phase changes.
 */
final class Secrecy implements Listener {

    /** Who gets told "[Kazi: Set own game mode...]". Off while the groups are secret. */
    private static final String FEEDBACK = "minecraft.admin.command_feedback";

    private final CollisionPlugin plugin;
    private final Map<UUID, PermissionAttachment> muted = new HashMap<>();

    Secrecy(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean on() {
        return plugin.settings().secrecy;
    }

    /** True while the groups must not know about each other. */
    private boolean secret() {
        return on() && !plugin.incursion().groupsRevealed();
    }

    /** Group B is whoever is listed under "group-b" in config.yml. Everyone else is group A. */
    boolean inB(String name) {
        return plugin.settings().groupB.stream().anyMatch(n -> n.equalsIgnoreCase(name));
    }

    boolean inB(Player p) {
        return inB(p.getName());
    }

    /** The Overworld this player's group lives in. */
    World home(String name) {
        return Bukkit.getWorld(inB(name) ? plugin.settings().worldB : plugin.settings().worldA);
    }

    private boolean sameGroup(Player a, Player b) {
        return inB(a) == inB(b);
    }

    private boolean canSee(Player a, Player b) {
        return !secret() || sameGroup(a, b);
    }

    private boolean canHear(Player a, Player b) {
        return !on() || sameGroup(a, b) || (plugin.settings().sharedChat && !secret());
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
            if (back == null && inB(p)) back = home(p.getName()); // no note yet: use their home world
            if (back == null) return;
            Location target = to.clone();
            target.setWorld(back);
            e.setTo(target);
        }
    }

    // ------------------------------------------------------------------
    //  Who sees whom
    // ------------------------------------------------------------------

    /** Apply the current rules to everyone. Call this whenever the rules change. */
    void refreshAll() {
        for (Player p : Bukkit.getOnlinePlayers()) refresh(p);
    }

    private void refresh(Player p) {
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.equals(p)) continue;
            if (canSee(p, other)) {
                p.showPlayer(plugin, other);
                other.showPlayer(plugin, p);
            } else {
                p.hidePlayer(plugin, other);
                other.hidePlayer(plugin, p);
            }
        }
        if (secret()) {
            muted.computeIfAbsent(p.getUniqueId(), id -> p.addAttachment(plugin, FEEDBACK, false));
        } else {
            PermissionAttachment old = muted.remove(p.getUniqueId());
            if (old != null) old.remove();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent e) {
        refresh(e.getPlayer());
        if (secret()) {
            Component text = e.joinMessage();
            e.joinMessage(null);
            tellGroup(e.getPlayer(), text);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent e) {
        muted.remove(e.getPlayer().getUniqueId());
        if (secret()) {
            Component text = e.quitMessage();
            e.quitMessage(null);
            tellGroup(e.getPlayer(), text);
        }
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) {
        refresh(e.getPlayer());
    }

    // ------------------------------------------------------------------
    //  Who hears whom
    // ------------------------------------------------------------------

    /** Show a message to this player and the rest of their group. */
    private void tellGroup(Player about, Component text) {
        if (text == null) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (sameGroup(p, about)) p.sendMessage(text);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        e.viewers().removeIf(v -> v instanceof Player p && !canHear(p, e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        if (!secret()) return;
        Component text = e.deathMessage();
        e.deathMessage(null);
        if (e.getShowDeathMessages()) tellGroup(e.getPlayer(), text);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAdvancement(PlayerAdvancementDoneEvent e) {
        if (!secret()) return;
        Component text = e.message();
        e.message(null);
        tellGroup(e.getPlayer(), text);
    }

    /** The server list would show everyone's names and how many are online. */
    @EventHandler
    public void onPing(PaperServerListPingEvent e) {
        if (secret()) e.setHidePlayers(true);
    }

    /** Commands that talk to other players don't go through the chat event, so they are handled here. */
    @EventHandler(ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!on()) return;
        Player sender = e.getPlayer();
        String[] parts = e.getMessage().substring(1).trim().split("\\s+", 3);
        String cmd = parts[0].toLowerCase(Locale.ROOT);
        if (cmd.startsWith("minecraft:")) cmd = cmd.substring("minecraft:".length());

        switch (cmd) {
            case "list" -> {
                if (!secret() || sender.isOp()) return;
                e.setCancelled(true);
                sender.sendMessage("/list is turned off.");
            }
            case "msg", "tell", "w" -> {
                if (parts.length < 3 || !reachesOthers(sender, parts[1])) return;
                e.setCancelled(true);
                sender.sendMessage(Component.translatable("argument.entity.notfound.player"));
            }
            case "me", "say" -> {
                if (parts.length < 2 || (cmd.equals("say") && !sender.hasPermission("minecraft.command.say"))) return;
                if (Bukkit.getOnlinePlayers().stream().allMatch(p -> canHear(p, sender))) return;
                e.setCancelled(true);
                String text = e.getMessage().trim().split("\\s+", 2)[1];
                Component line = cmd.equals("me")
                        ? Component.translatable("chat.type.emote", Component.text(sender.getName()), Component.text(text))
                        : Component.translatable("chat.type.announcement", Component.text(sender.getName()), Component.text(text));
                tellGroup(sender, line);
                Bukkit.getConsoleSender().sendMessage(line);
            }
            default -> { }
        }
    }

    /** Would this command target include someone the sender isn't allowed to talk to? */
    private boolean reachesOthers(CommandSender sender, String target) {
        Player from = (Player) sender;
        if (!target.startsWith("@")) {
            Player to = Bukkit.getPlayerExact(target);
            return to != null && !canHear(from, to);
        }
        try {
            List<Entity> targets = Bukkit.selectEntities(sender, target);
            return targets.stream().anyMatch(t -> t instanceof Player to && !canHear(from, to));
        } catch (IllegalArgumentException ex) {
            return false; // not a valid selector; the command itself will say so
        }
    }
}
