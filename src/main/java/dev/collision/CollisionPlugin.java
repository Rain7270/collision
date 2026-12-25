package dev.collision;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;

public final class CollisionPlugin extends JavaPlugin {

    private Settings settings;
    private boolean autoBuild;
    private SkyMap sky;
    private Ground ground;
    private SkyBuilder builder;
    private Flipper flipper;
    private Secrecy secrecy;
    private Spawns spawns;
    private BarrierManager barrier;
    private TransitionManager transitions;
    private ChunkSyncManager sync;
    private IncursionManager incursion;
    private SkyCurtain curtain;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        addMissingSettings();
        settings = Settings.load(this);
        autoBuild = settings.autoBuildOnStart;

        sky = new SkyMap(this);
        ground = new Ground(this);
        spawns = new Spawns(this);
        ensureWorld(settings.worldA);
        if (ensureWorld(settings.worldB)) spawns.alignNewWorld();

        builder = new SkyBuilder(this);
        flipper = new Flipper(this);
        secrecy = new Secrecy(this);
        transitions = new TransitionManager(this);
        barrier = new BarrierManager(this);
        sync = new ChunkSyncManager(this);
        incursion = new IncursionManager(this);
        curtain = new SkyCurtain(this);

        for (Listener l : new Listener[]{sky, new CollisionListener(this), new SkyGuard(this), secrecy, spawns,
                transitions, barrier, sync, incursion, curtain}) {
            Bukkit.getPluginManager().registerEvents(l, this);
        }

        sky.start();
        builder.start();
        transitions.start();
        barrier.start();
        sync.start();
        incursion.start();
        secrecy.refreshAll();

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
        if (incursion != null) incursion.stop();
        if (sync != null) sync.stop();
        if (builder != null) builder.stop();
    }

    void reloadSettings() {
        reloadConfig();
        settings = Settings.load(this);
        builder.settingsChanged();
        secrecy.refreshAll();
    }

    /** An older config.yml keeps its values and comments, and gains any settings that are new. */
    private void addMissingSettings() {
        FileConfiguration config = getConfig();
        if (config.getDefaults() == null) return;
        boolean missing = config.isSet("auto-build"); // replaced by autobuild.enabled-by-default
        config.set("auto-build", null);
        for (String key : config.getDefaults().getKeys(true)) {
            if (!config.isSet(key)) missing = true;
        }
        if (!missing) return;
        config.options().copyDefaults(true);
        saveConfig();
        getLogger().info("Added new settings to config.yml.");
    }

    Settings settings() { return settings; }
    SkyMap sky() { return sky; }
    Ground ground() { return ground; }
    SkyBuilder builder() { return builder; }
    Flipper flipper() { return flipper; }
    Secrecy secrecy() { return secrecy; }
    Spawns spawns() { return spawns; }
    SkyCurtain curtain() { return curtain; }
    BarrierManager barrier() { return barrier; }
    TransitionManager transitions() { return transitions; }
    ChunkSyncManager sync() { return sync; }
    IncursionManager incursion() { return incursion; }

    boolean autoBuild() { return autoBuild; }
    void autoBuild(boolean on) { autoBuild = on; }

    /** Run on the server thread, unless the plugin is shutting down. */
    void onMain(Runnable work) {
        if (isEnabled()) Bukkit.getScheduler().runTask(this, work);
    }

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

    /** Loads the world. Returns true if it was brand new. */
    private boolean ensureWorld(String name) {
        if (Bukkit.getWorld(name) != null) return false;
        getLogger().info("World '" + name + "' is not loaded. Loading it (or creating it if the folder doesn't exist)...");
        boolean existed = spawns.worldFolderExists(name);
        World created = new WorldCreator(name).createWorld();
        if (created == null) {
            getLogger().severe("Could not load or create world '" + name + "'.");
            return false;
        }
        return !existed;
    }
}
