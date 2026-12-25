package dev.collision;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

final class CollisionCommand implements TabExecutor {

    private static final List<String> SUBS = List.of("build", "clear", "flip", "status", "reload", "auto", "speed", "incursion");
    private static final List<String> EVENT_SUBS = List.of("status", "start", "skip", "stop", "reset");

    private final CollisionPlugin plugin;

    CollisionCommand(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("preload")) {
            preload(sender);
            return true;
        }
        if (args.length == 0) {
            help(sender);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "build" -> queue(sender, args, true);
            case "clear" -> queue(sender, args, false);
            case "flip" -> {
                if (sender instanceof Player player) {
                    plugin.flipper().flip(player, true);
                } else {
                    say(sender, "Run this in-game.");
                }
            }
            case "status" -> status(sender);
            case "reload" -> {
                plugin.reloadSettings();
                say(sender, "Config reloaded. (Height settings only affect chunks built from now on.)");
            }
            case "incursion" -> incursion(sender, args);
            case "auto" -> {
                if (args.length < 2 || !(args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
                    say(sender, "Auto-build is " + (plugin.autoBuild() ? "on" : "off")
                            + ". Use /collision auto on|off");
                    return true;
                }
                plugin.autoBuild(args[1].equalsIgnoreCase("on"));
                say(sender, "Auto-build is now " + args[1].toLowerCase(Locale.ROOT)
                        + " until the next restart. Areas already loaded may need /collision build.");
            }
            case "speed" -> {
                if (args.length < 2) {
                    say(sender, "Speed is " + plugin.settings().msPerTick + " ms per tick. Use /collision speed 1-45");
                    return true;
                }
                try {
                    set("ms-per-tick", Math.max(1, Math.min(45, Integer.parseInt(args[1]))));
                    say(sender, "Speed is now " + plugin.settings().msPerTick + " ms per tick.");
                } catch (NumberFormatException ex) {
                    say(sender, "Speed must be a number from 1 to 45.");
                }
            }
            default -> help(sender);
        }
        return true;
    }

    /** Change one config value, save it, and apply it right away. */
    /** Builds the hidden sky around both spawns. Only with nobody online, or they would see it being built. */
    private void preload(CommandSender sender) {
        if (!Bukkit.getOnlinePlayers().isEmpty()) {
            say(sender, "Preload needs an empty server. Run it from the console.");
            return;
        }
        if (!plugin.incursion().hidingSky()) {
            say(sender, "Preload only works before an incursion. Try /collision incursion reset.");
            return;
        }
        int radius = plugin.settings().buildRadius;
        for (World world : plugin.pairWorlds()) {
            int cx = world.getSpawnLocation().getBlockX() >> 4;
            int cz = world.getSpawnLocation().getBlockZ() >> 4;
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    plugin.builder().request(world, cx + dx, cz + dz, SkyBuilder.Kind.BUILD, false);
                }
            }
        }
        say(sender, "Preloading the hidden sky. Keep players out until /collision status shows 0 waiting.");
    }

    private void set(String key, Object value) {
        plugin.reloadConfig(); // keep any hand edits made to config.yml
        plugin.getConfig().set(key, value);
        plugin.saveConfig();
        plugin.reloadSettings();
    }

    private void queue(CommandSender sender, String[] args, boolean build) {
        if (!(sender instanceof Player player)) {
            say(sender, "Run this in-game, it works around your position.");
            return;
        }
        if (plugin.partnerOf(player.getWorld()) == null) {
            say(sender, "Stand in '" + plugin.settings().worldA + "' or '" + plugin.settings().worldB + "' first.");
            return;
        }

        int radius = 6;
        if (args.length > 1) {
            try {
                radius = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                say(sender, "Radius must be a number of chunks, e.g. /collision build 8");
                return;
            }
        }
        radius = Math.max(1, Math.min(16, radius));

        int pcx = player.getLocation().getBlockX() >> 4;
        int pcz = player.getLocation().getBlockZ() >> 4;
        int count = 0;

        SkyBuilder.Kind kind = build ? SkyBuilder.Kind.BUILD : SkyBuilder.Kind.CLEAR;
        // Nearest first, so the result shows up around you right away.
        for (int r = 0; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    for (World world : plugin.pairWorlds()) {
                        if (!plugin.builder().request(world, pcx + dx, pcz + dz, kind, false)) {
                            say(sender, "The queue is full. Wait for it to shrink, then run this again.");
                            return;
                        }
                        count++;
                    }
                }
            }
        }

        say(sender, (build ? "Building" : "Clearing") + " the sky for up to " + count
                + " chunks (both worlds). Check progress with /collision status.");
        if (!build && (plugin.autoBuild() || plugin.incursion().phase() == IncursionManager.Phase.OPEN
                || plugin.incursion().phase() == IncursionManager.Phase.CONSTRUCTION)) {
            say(sender, "Note: the sky is being built automatically right now, so cleared chunks will come back.");
        }
    }

    private void status(CommandSender sender) {
        SkyBuilder b = plugin.builder();
        say(sender, "Incursion: " + plugin.incursion().describe());
        say(sender, "Sky chunks waiting: " + b.waitingCount() + " | in progress: " + b.activeCount()
                + " | failed: " + b.failedCount() + " | finished since start: " + b.chunksDone()
                + String.format(Locale.ROOT, " (%.1f ms each, %d blocks changed)", b.averageMs(), b.blocksChanged()));
        say(sender, "Changed chunks waiting to sync: " + plugin.sync().dirtyCount()
                + " | outdated but not loaded: " + plugin.sync().staleCount());
    }

    private void incursion(CommandSender sender, String[] args) {
        IncursionManager event = plugin.incursion();
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "status";
        if (!action.equals("status") && !plugin.settings().incursionEnabled) {
            say(sender, "The incursion is turned off. Set incursion.enabled to true and restart.");
            return;
        }
        switch (action) {
            case "status" -> { }
            case "start" -> {
                if (event.phase() != IncursionManager.Phase.NORMAL && event.phase() != IncursionManager.Phase.ENDED) {
                    say(sender, "It has already started.");
                } else {
                    event.startNow();
                }
            }
            case "skip" -> {
                if (!event.skip()) say(sender, "This phase can't be skipped.");
            }
            case "stop" -> event.end();
            case "reset" -> event.reset();
            default -> {
                say(sender, "Use /collision incursion status|start|skip|stop|reset");
                return;
            }
        }
        say(sender, "Incursion: " + event.describe());
    }

    private void help(CommandSender sender) {
        say(sender, "/collision build [radius]  - build the sky around you (radius in chunks, default 6)");
        say(sender, "/collision clear [radius]  - remove the sky around you");
        say(sender, "/collision flip            - flip to the other world right now");
        say(sender, "/collision status          - builder progress");
        say(sender, "/collision reload          - reload config.yml");
        say(sender, "/collision auto on|off     - turn auto-build on or off until the next restart");
        say(sender, "/collision incursion       - status, start, skip, stop or reset the event");
        say(sender, "/collision speed <1-45>    - build time per tick in ms");
    }

    private static void say(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.AQUA));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return SUBS.stream().filter(s -> s.startsWith(prefix)).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("incursion")) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return EVENT_SUBS.stream().filter(s -> s.startsWith(prefix)).toList();
        }
        return List.of();
    }
}
