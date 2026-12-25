package dev.collision;

import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/** Values read from config.yml. */
final class Settings {

    enum FluidMode { SOLID, REAL }

    enum BarrierVisual { PARTICLES, NONE }

    final String worldA;
    final String worldB;
    final int sliceBottomY;
    final int skyTopY;
    final int skyMinY;
    final boolean autoBuildOnStart;
    final int msPerTick;
    final FluidMode fluidMode;
    final Material waterSub;
    final Material lavaSub;
    final Material cap; // null = no cap
    final BlockData capData;
    final boolean flipEffects;
    final int flipCooldownMs;

    final boolean secrecy;
    final List<String> groupB;

    final int chunksPerSecond;
    final int maxConcurrentLoads;
    final int groundGap;
    final int buildRadius;

    final boolean incursionEnabled;
    final int delaySeconds;
    final int warningSeconds;
    final int darknessSeconds;
    final boolean nightVision;
    final boolean sharedChat;

    final boolean barrierEnabled;
    final int barrierY;
    final BarrierVisual barrierVisual;

    final boolean syncEnabled;
    final int syncDelaySeconds;
    final int syncCheckMinutes;

    final boolean fallProtection;
    final int protectionSeconds;
    final int transitionCooldownSeconds;

    private Settings(FileConfiguration c, Logger log) {
        worldA = c.getString("world-a", "world");
        worldB = c.getString("world-b", "world_b");
        sliceBottomY = c.getInt("slice-bottom-y", 0);
        skyTopY = c.getInt("sky-top-y", 319);
        skyMinY = c.getInt("sky-min-y", 190);
        autoBuildOnStart = c.getBoolean("autobuild.enabled-by-default", false);
        msPerTick = range(c, log, "ms-per-tick", 10, 1, 45);

        fluidMode = choice(c, log, "fluid-mode", FluidMode.SOLID);
        waterSub = material(c.getString("water-replacement"), Material.BLUE_STAINED_GLASS, log);
        lavaSub = material(c.getString("lava-replacement"), Material.MAGMA_BLOCK, log);

        String capName = c.getString("top-cap", "BEDROCK");
        cap = "NONE".equalsIgnoreCase(capName) ? null : material(capName, Material.BEDROCK, log);
        capData = cap == null ? null : cap.createBlockData();

        flipEffects = c.getBoolean("flip.effects", true);
        flipCooldownMs = Math.max(0, c.getInt("flip.cooldown-ms", 2000));

        secrecy = c.getBoolean("secrecy", true);
        groupB = List.copyOf(c.getStringList("group-b"));

        chunksPerSecond = range(c, log, "construction.chunks-per-second", 2, 1, 40);
        maxConcurrentLoads = range(c, log, "construction.max-concurrent-loads", 4, 1, 32);
        groundGap = range(c, log, "construction.ground-gap", 8, 3, 64);
        buildRadius = range(c, log, "construction.radius", 6, 2, 16);

        incursionEnabled = c.getBoolean("incursion.enabled", true);
        delaySeconds = seconds(c, log, "incursion.delay-minutes", 90, 60);
        warningSeconds = seconds(c, log, "incursion.warning-minutes", 5, 60);
        darknessSeconds = seconds(c, log, "incursion.darkness-duration-seconds", 30, 1);
        nightVision = c.getBoolean("incursion.night-vision", true);
        sharedChat = c.getBoolean("incursion.shared-chat", false);

        barrierEnabled = c.getBoolean("barrier.enabled", true);
        barrierY = c.getInt("barrier.height", 160);
        barrierVisual = choice(c, log, "barrier.visual", BarrierVisual.PARTICLES);

        syncEnabled = c.getBoolean("sync.enabled", true);
        syncDelaySeconds = range(c, log, "sync.batch-delay-seconds", 4, 1, 60);
        syncCheckMinutes = range(c, log, "sync.consistency-check-interval-minutes", 10, 0, 1440);

        fallProtection = c.getBoolean("transition.fall-protection", true);
        protectionSeconds = range(c, log, "transition.protection-timeout-seconds", 15, 1, 120);
        transitionCooldownSeconds = range(c, log, "transition.cooldown-seconds", 3, 0, 60);

        if (worldA.equals(worldB)) {
            log.severe("world-a and world-b are the same world. Nothing will work until they differ.");
        }
        if (skyTopY <= sliceBottomY) {
            log.warning("sky-top-y must be higher than slice-bottom-y.");
        }
        if (barrierY <= sliceBottomY || barrierY >= skyTopY) {
            log.warning("barrier.height must be between slice-bottom-y and sky-top-y.");
        }
    }

    static Settings load(JavaPlugin plugin) {
        return new Settings(plugin.getConfig(), plugin.getLogger());
    }

    /** Reflection constant: a block at height y in one world shows up at (mirror() - y) in the other. */
    int mirror() {
        return sliceBottomY + skyTopY;
    }

    private static int range(FileConfiguration c, Logger log, String key, int fallback, int min, int max) {
        int value = c.getInt(key, fallback);
        int fixed = Math.max(min, Math.min(max, value));
        if (fixed != value) log.warning(key + " must be from " + min + " to " + max + ". Using " + fixed + ".");
        return fixed;
    }

    /** A duration written in the given unit (decimals allowed), in seconds. */
    private static int seconds(FileConfiguration c, Logger log, String key, double fallback, int unit) {
        double value = c.getDouble(key, fallback);
        if (value < 0) {
            log.warning(key + " can't be negative. Using " + fallback + ".");
            value = fallback;
        }
        return (int) Math.round(Math.min(value * unit, 30L * 24 * 3600));
    }

    private static <E extends Enum<E>> E choice(FileConfiguration c, Logger log, String key, E fallback) {
        String text = c.getString(key, fallback.name()).toUpperCase(Locale.ROOT);
        for (E option : fallback.getDeclaringClass().getEnumConstants()) {
            if (option.name().equals(text)) return option;
        }
        log.warning(key + " can't be '" + text + "'. Using " + fallback + ".");
        return fallback;
    }

    private static Material material(String name, Material fallback, Logger log) {
        Material m = name == null ? null : Material.matchMaterial(name);
        if (m == null || !m.isBlock()) {
            log.warning("'" + name + "' is not a valid block. Using " + fallback + ".");
            return fallback;
        }
        return m;
    }
}
