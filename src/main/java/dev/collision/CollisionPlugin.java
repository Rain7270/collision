package dev.collision;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;

public final class CollisionPlugin extends JavaPlugin {

    private Settings settings;
    private SkyBuilder builder;
    private Flipper flipper;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        settings = Settings.load(this);

        ensureWorld(settings.worldA);
        ensureWorld(settings.worldB);

        builder = new SkyBuilder(this);
        flipper = new Flipper(this);
        builder.start();

        Bukkit.getPluginManager().registerEvents(new CollisionListener(this), this);
        Bukkit.getPluginManager().registerEvents(new Secrecy(this), this);

        PluginCommand command = getCommand("collision");
        if (command != null) {
            CollisionCommand handler = new CollisionCommand(this);
            command.setExecutor(handler);
            command.setTabCompleter(handler);
        }

        getLogger().info("Collision ready: '" + settings.worldA + "' <-> '" + settings.worldB + "'.");
    }

    @Override
    public void onDisable() {
        if (builder != null) {
            builder.stop();
        }
    }

    void reloadSettings() {
        reloadConfig();
        settings = Settings.load(this);
    }

    Settings settings() { return settings; }
    SkyBuilder builder() { return builder; }
    Flipper flipper() { return flipper; }

    /** The world that hangs in the sky of the given world, or null if it isn't part of the pair. */
    World partnerOf(World world) {
        String name = world.getName();
        if (name.equals(settings.worldA)) return Bukkit.getWorld(settings.worldB);
        if (name.equals(settings.worldB)) return Bukkit.getWorld(settings.worldA);
        return null;
    }

    List<World> pairWorlds() {
        List<World> list = new ArrayList<>();
        World a = Bukkit.getWorld(settings.worldA);
        World b = Bukkit.getWorld(settings.worldB);
        if (a != null) list.add(a);
        if (b != null) list.add(b);
        return list;
    }

    private void ensureWorld(String name) {
        if (Bukkit.getWorld(name) != null) return;
        getLogger().info("World '" + name + "' is not loaded. Loading it (or creating it if the folder doesn't exist)...");
        World created = new WorldCreator(name).createWorld();
        if (created == null) {
            getLogger().severe("Could not load or create world '" + name + "'.");
        }
    }
}
