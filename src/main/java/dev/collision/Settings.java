package dev.collision;

import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.logging.Logger;

/** Values read from config.yml. */
final class Settings {

    enum FluidMode { SOLID, REAL }

    final String worldA;
    final String worldB;
    final int sliceBottomY;
    final int skyTopY;
    final int skyMinY;
    final boolean autoBuild;
    final int msPerTick;
    final FluidMode fluidMode;
    final Material waterSub;
    final Material lavaSub;
    final Material cap; // null = no cap
    final boolean flipEffects;
    final int flipCooldownMs;

    private Settings(FileConfiguration c, Logger log) {
        worldA = c.getString("world-a", "world");
        worldB = c.getString("world-b", "world_b");
        sliceBottomY = c.getInt("slice-bottom-y", 0);
        skyTopY = c.getInt("sky-top-y", 319);
        skyMinY = c.getInt("sky-min-y", 190);
        autoBuild = c.getBoolean("auto-build", true);
        msPerTick = Math.max(1, Math.min(45, c.getInt("ms-per-tick", 20)));

        FluidMode fm;
        try {
            fm = FluidMode.valueOf(c.getString("fluid-mode", "SOLID").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            log.warning("fluid-mode must be SOLID or REAL. Using SOLID.");
            fm = FluidMode.SOLID;
        }
        fluidMode = fm;

        waterSub = material(c.getString("water-replacement"), Material.BLUE_STAINED_GLASS, log);
        lavaSub = material(c.getString("lava-replacement"), Material.MAGMA_BLOCK, log);

        String capName = c.getString("top-cap", "BEDROCK");
        cap = "NONE".equalsIgnoreCase(capName) ? null : material(capName, Material.BEDROCK, log);

        flipEffects = c.getBoolean("flip.effects", true);
        flipCooldownMs = Math.max(0, c.getInt("flip.cooldown-ms", 2000));

        if (mirror() - skyMinY >= skyMinY) {
            log.warning("sky-min-y is too low for these heights. The copied terrain will be "
                    + "cut off at y=" + maxCopyY() + ". Raise sky-min-y or lower slice-bottom-y.");
        }
    }

    static Settings load(JavaPlugin plugin) {
        return new Settings(plugin.getConfig(), plugin.getLogger());
    }

    /** Reflection constant: a block at height y in one world shows up at (mirror() - y) in the other. */
    int mirror() {
        return sliceBottomY + skyTopY;
    }

    /** Highest original height that gets copied into the sky. */
    int maxCopyY() {
        return Math.min(mirror() - skyMinY, skyMinY - 1);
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
