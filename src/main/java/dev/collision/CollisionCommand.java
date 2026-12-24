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

    private static final List<String> SUBS = List.of("build", "clear", "flip", "status", "reload", "auto", "speed");

    private final CollisionPlugin plugin;

    CollisionCommand(CollisionPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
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
            case "status" -> say(sender, "Chunks waiting for partner data: "
                    + (plugin.builder().pendingCount() - plugin.builder().queuedCount())
                    + " | ready to build: " + plugin.builder().queuedCount());
            case "reload" -> {
                plugin.reloadSettings();
                say(sender, "Config reloaded. (Height settings only affect chunks built from now on.)");
            }
            case "auto" -> {
                if (args.length < 2 || !(args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
                    say(sender, "Auto-build is " + (plugin.settings().autoBuild ? "on" : "off")
                            + ". Use /collision auto on|off");
                    return true;
                }
                set("auto-build", args[1].equalsIgnoreCase("on"));
                say(sender, "Auto-build is now " + args[1].toLowerCase(Locale.ROOT)
                        + ". Areas already loaded may need /collision build.");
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

        for (World world : plugin.pairWorlds()) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    world.getChunkAtAsync(pcx + dx, pcz + dz, true).thenAccept(chunk ->
                            Bukkit.getScheduler().runTask(plugin, () -> {
                                if (build) plugin.builder().requestBuild(chunk);
                                else plugin.builder().requestClear(chunk);
                            }));
                    count++;
                }
            }
        }

        say(sender, (build ? "Building" : "Clearing") + " the sky for up to " + count
                + " chunks (both worlds). Check progress with /collision status.");
        if (!build && plugin.settings().autoBuild) {
            say(sender, "Note: auto-build is on, so cleared chunks rebuild when they next load. "
                    + "Set auto-build: false in config.yml if you want them to stay empty.");
        }
    }

    private void help(CommandSender sender) {
        say(sender, "/collision build [radius]  - build the sky around you (radius in chunks, default 6)");
        say(sender, "/collision clear [radius]  - remove the sky around you");
        say(sender, "/collision flip            - flip to the other world right now");
        say(sender, "/collision status          - builder progress");
        say(sender, "/collision reload          - reload config.yml");
        say(sender, "/collision auto on|off     - turn auto-build on or off");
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
        return List.of();
    }
}
