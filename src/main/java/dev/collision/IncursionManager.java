package dev.collision;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

/** Runs the event from start to finish. The phase and the time left survive a restart. */
final class IncursionManager implements Listener {

    enum Phase {
        /** No event. The plugin works by hand, as version 1.0 did. */
        OFF,
        /** Normal play while the countdown runs. */
        NORMAL,
        WARNING,
        DARKNESS,
        CONSTRUCTION,
        /** The barrier can be crossed and the groups can see each other. */
        OPEN,
        /** Stopped by an admin: hidden from each other again, barrier closed. */
        ENDED
    }

    private static final long MIDNIGHT = 18000;
    /** How far the far side of the barrier must be ready before it opens, in chunks. */
    private static final int LANDING_RADIUS = 3;

    private record Want(World world, int cx, int cz, int distance) { }

    /** A point the sky is built around. */
    private record Centre(World world, int cx, int cz) { }

    private final CollisionPlugin plugin;
    private final File file;
    private Phase phase = Phase.OFF;
    private double secondsLeft;
    private final List<Centre> centres = new ArrayList<>();   // fixed when construction starts
    private List<Want> required = List.of();
    private int requiredDone;
    private double budget;
    private boolean skyExpected;
    private int ticks;
    private long darknessFrom;
    private int blind;          // ticks of this class (10 a second) spent in construction
    private boolean revealed;

    IncursionManager(CollisionPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "incursion.yml");
    }

    // ------------------------------------------------------------------
    //  What the rest of the plugin asks
    // ------------------------------------------------------------------

    Phase phase() { return phase; }

    /** True while an already built sky must not be shown to players. */
    boolean hidingSky() {
        return switch (phase) {
            case NORMAL, WARNING, DARKNESS -> true;
            case CONSTRUCTION -> !revealed;
            default -> false;
        };
    }

    boolean groupsRevealed() { return phase == Phase.OPEN; }

    /** Touching the sky must not be a way around a closed barrier. */
    boolean touchToFlip() {
        return phase == Phase.OFF || phase == Phase.OPEN;
    }

    /** Once the event is over, players still in the wrong world are brought home. */
    boolean sendsHome() { return phase == Phase.ENDED; }

    /** False until a sky has been asked for, so nobody has to remember changes for a sky that isn't there. */
    boolean skyExpected() { return skyExpected || plugin.autoBuild(); }

    void expectSky() {
        if (!skyExpected) {
            skyExpected = true;
            save();
        }
    }

    String describe() {
        return switch (phase) {
            case OFF -> "off";
            case NORMAL -> "normal play, warning in " + time(secondsLeft);
            case WARNING -> "warning, darkness in " + time(secondsLeft);
            case DARKNESS -> "darkness, construction in " + time(secondsLeft);
            case CONSTRUCTION -> "construction, " + requiredDone + " of " + required.size() + " chunks ready"
                    + failedText();
            case OPEN -> "open";
            case ENDED -> "ended";
        };
    }

    private String failedText() {
        long failed = required.stream().filter(w -> plugin.builder().hasFailed(Pos.of(w.world, w.cx, w.cz))).count();
        return failed == 0 ? "" : " (" + failed + " failed and will stay sealed)";
    }

    private static String time(double seconds) {
        int s = (int) Math.ceil(seconds);
        return s >= 60 ? (s / 60) + "m " + (s % 60) + "s" : s + "s";
    }

    // ------------------------------------------------------------------
    //  Start, stop, save
    // ------------------------------------------------------------------

    void start() {
        load();
        boolean fresh = phase == Phase.OFF;
        if (!plugin.settings().incursionEnabled) phase = Phase.OFF;
        else if (phase == Phase.OFF) begin(Phase.NORMAL);
        if (phase == Phase.CONSTRUCTION) planConstruction();
        if (phase == Phase.OPEN) plugin.barrier().setActive(true);
        if (!fresh && phase != Phase.OFF) plugin.getLogger().info("Incursion: " + describe() + ".");
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
    }

    void stop() {
        for (Player p : Bukkit.getOnlinePlayers()) p.resetPlayerTime();
        save();
    }

    private void load() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        try {
            phase = Phase.valueOf(y.getString("phase", "OFF"));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("incursion.yml has an unknown phase. Starting the countdown again.");
        }
        secondsLeft = Math.max(0, y.getDouble("seconds-left", 0));
        skyExpected = y.getBoolean("sky-expected", false);
        for (String line : y.getStringList("centres")) {
            String[] part = line.split(" ");
            if (part.length != 3) continue;
            World world = Bukkit.getWorld(part[2]);
            if (world != null) centres.add(new Centre(world, Integer.parseInt(part[0]), Integer.parseInt(part[1])));
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("phase", phase.name());
        y.set("seconds-left", Math.round(secondsLeft * 10) / 10.0);
        y.set("sky-expected", skyExpected);
        y.set("centres", centres.stream().map(c -> c.cx + " " + c.cz + " " + c.world.getName()).toList());
        try {
            y.save(file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Couldn't save incursion.yml.", ex);
        }
    }

    // ------------------------------------------------------------------
    //  Admin controls
    // ------------------------------------------------------------------

    void startNow() { begin(Phase.WARNING); }

    /** Restart the countdown from the beginning. */
    void reset() {
        close();
        begin(Phase.NORMAL);
    }

    /** Go straight to the next phase. Construction can't be skipped, because the barrier needs it. */
    boolean skip() {
        switch (phase) {
            case NORMAL -> begin(Phase.WARNING);
            case WARNING -> begin(Phase.DARKNESS);
            case DARKNESS -> begin(Phase.CONSTRUCTION);
            default -> { return false; }
        }
        return true;
    }

    void end() {
        close();
        begin(Phase.ENDED);
        for (Player p : Bukkit.getOnlinePlayers()) plugin.transitions().sendHome(p);
    }

    private void close() {
        plugin.barrier().setActive(false);
        centres.clear();
        required = List.of();
        for (Player p : Bukkit.getOnlinePlayers()) p.resetPlayerTime();
    }

    // ------------------------------------------------------------------
    //  Phases
    // ------------------------------------------------------------------

    private void begin(Phase next) {
        Settings s = plugin.settings();
        phase = next;
        switch (next) {
            case NORMAL -> secondsLeft = s.delaySeconds;
            case WARNING -> {
                secondsLeft = s.warningSeconds;
                announce("Something is coming", "You have " + time(secondsLeft) + " to prepare.", Sound.ENTITY_ELDER_GUARDIAN_CURSE);
            }
            case DARKNESS -> {
                secondsLeft = s.darknessSeconds;
                darknessFrom = -1;
                announce("The light is fading", "", Sound.AMBIENT_CAVE);
            }
            case CONSTRUCTION -> {
                secondsLeft = 0;
                budget = 0;
                blind = 0;
                revealed = false;
                skyExpected = true;
                chooseCentres();
                planConstruction();
                announce("Brace yourself", "", Sound.ENTITY_WITHER_SPAWN);
            }
            case OPEN -> {
                secondsLeft = 0;
                plugin.barrier().setActive(true);
                for (Player p : Bukkit.getOnlinePlayers()) p.resetPlayerTime();
                announce("Look up", "You are not alone.", Sound.ENTITY_ENDER_DRAGON_GROWL);
            }
            case ENDED, OFF -> secondsLeft = 0;
        }
        if (plugin.secrecy() != null) plugin.secrecy().refreshAll();
        save();
        plugin.getLogger().info("Incursion: " + describe() + ".");
    }

    private void announce(String title, String text, Sound sound) {
        Component head = Component.text(title, NamedTextColor.LIGHT_PURPLE);
        Component body = Component.text(text, NamedTextColor.GRAY);
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.showTitle(Title.title(head, body));
            p.sendMessage(text.isEmpty() ? head : head.append(Component.text(". ")).append(body));
            p.playSound(p.getLocation(), sound, 1f, 0.6f);
        }
    }

    /** Every 2 ticks, so the light fades smoothly. Everything else happens once a second. */
    private void tick() {
        ticks++;
        if (phase == Phase.OFF || phase == Phase.ENDED) return;
        boolean second = ticks % 10 == 0;
        boolean anyone = !Bukkit.getOnlinePlayers().isEmpty();

        if (phase == Phase.DARKNESS || phase == Phase.CONSTRUCTION) darken();
        if (phase == Phase.CONSTRUCTION) {
            feedConstruction();
            countdown();
        }
        if (!second) return;

        if (plugin.settings().nightVision && (phase == Phase.CONSTRUCTION || phase == Phase.OPEN)) giveSight();
        if (phase == Phase.OPEN) {
            if (ticks % 20 == 0) followPlayers();
            return;
        }
        if (phase == Phase.CONSTRUCTION || !anyone) return; // an empty server doesn't use up the countdown

        double before = secondsLeft;
        secondsLeft -= 1;
        if (phase == Phase.WARNING) {
            for (int mark : new int[]{60, 10}) {
                if (before > mark && secondsLeft <= mark) announce("Something is coming", time(mark) + " left.", Sound.ENTITY_ELDER_GUARDIAN_CURSE);
            }
        }
        if (secondsLeft <= 0) {
            begin(switch (phase) {
                case NORMAL -> Phase.WARNING;
                case WARNING -> Phase.DARKNESS;
                default -> Phase.CONSTRUCTION;
            });
        } else if ((int) secondsLeft % 15 == 0) {
            save();
        }
    }

    // ------------------------------------------------------------------
    //  Darkness
    // ------------------------------------------------------------------

    /** Changes what players see, never the time of the world itself. */
    private void darken() {
        double done = 1;
        if (phase == Phase.DARKNESS) {
            double total = Math.max(1, plugin.settings().darknessSeconds);
            done = Math.min(1, 1 - (secondsLeft - (ticks % 10) / 10.0) / total);
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (plugin.partnerOf(p.getWorld()) == null) continue;
            long now = p.getWorld().getTime();
            long goal = now > MIDNIGHT ? now : MIDNIGHT; // already late at night: leave it there
            p.setPlayerTime(Math.round(now + (goal - now) * Math.max(0, done)), false);
        }
    }

    /** The sky blocks all light, so without this the other world would be invisible in the dark. */
    private void giveSight() {
        if (ticks % 50 != 0) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location loc = p.getLocation();
            if (plugin.sky().floor(p.getWorld(), loc.getBlockX(), loc.getBlockZ()) == SkyMap.NONE) continue;
            PotionEffect has = p.getPotionEffect(PotionEffectType.NIGHT_VISION);
            // Longer than the gap between calls, because the effect flickers in its last 10 seconds.
            if (has != null && (has.isInfinite() || has.getDuration() > 340)) continue;
            p.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, 400, 0, true, false, false));
        }
    }

    // ------------------------------------------------------------------
    //  Construction
    // ------------------------------------------------------------------

    private void chooseCentres() {
        centres.clear();
        for (World world : plugin.pairWorlds()) {
            Location spawn = world.getSpawnLocation();
            centres.add(new Centre(world, spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4));
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (plugin.partnerOf(p.getWorld()) == null) continue;
            Location loc = p.getLocation();
            Centre c = new Centre(p.getWorld(), loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
            if (!centres.contains(c)) centres.add(c);
        }
    }

    /** Everything that must be ready before the barrier opens, nearest first. */
    private void planConstruction() {
        required = around(centres, plugin.settings().buildRadius, LANDING_RADIUS);
        requiredDone = 0;
    }

    /** The sky around each centre, plus a smaller patch on the far side for people who cross there. */
    private List<Want> around(Collection<Centre> points, int radius, int farRadius) {
        Map<Pos, Want> wants = new LinkedHashMap<>();
        for (Centre c : points) {
            World partner = plugin.partnerOf(c.world);
            if (partner == null) continue;
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    int d = Math.max(Math.abs(dx), Math.abs(dz));
                    add(wants, new Want(c.world, c.cx + dx, c.cz + dz, d));
                    if (d <= farRadius) add(wants, new Want(partner, c.cx + dx, c.cz + dz, d));
                }
            }
        }
        List<Want> list = new ArrayList<>(wants.values());
        list.sort(Comparator.comparingInt(Want::distance));
        return list;
    }

    private static void add(Map<Pos, Want> wants, Want want) {
        wants.merge(Pos.of(want.world, want.cx, want.cz), want, (a, b) -> a.distance <= b.distance ? a : b);
    }

    /** Hands chunks to the builder at the configured pace. countdown() opens the barrier. */
    private void feedConstruction() {
        SkyBuilder builder = plugin.builder();
        budget = Math.min(budget + plugin.settings().chunksPerSecond / 10.0, plugin.settings().chunksPerSecond);
        int done = 0;
        for (Want w : required) {
            if (builder.isBuilt(w.world, w.cx, w.cz) || builder.hasFailed(Pos.of(w.world, w.cx, w.cz))) {
                done++;
            } else if (budget >= 1 && !builder.isQueued(w.world, w.cx, w.cz)) {
                builder.request(w.world, w.cx, w.cz, SkyBuilder.Kind.BUILD, true);
                budget--;
            }
        }
        requiredDone = done;
    }

    /** 30 seconds of blindness with a ticking clock. The sky is resent 2 seconds before the end. */
    private void countdown() {
        if (Bukkit.getOnlinePlayers().isEmpty()) return;
        if (blind >= 300) {
            for (Player p : Bukkit.getOnlinePlayers()) p.removePotionEffect(PotionEffectType.BLINDNESS);
            begin(Phase.OPEN);
            return;
        }
        if (blind >= 280 && !revealed) {
            revealed = true;
            plugin.curtain().reveal();
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 40, 0, false, false, false));
            if (blind % 10 == 0) {
                p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 1f, blind / 10 % 2 == 0 ? 2f : 1.5f);
            }
        }
        blind++;
    }

    /** While the barrier is open, keep both sides ready around everyone as they travel. */
    private void followPlayers() {
        List<Centre> points = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (plugin.partnerOf(p.getWorld()) == null) continue;
            Location loc = p.getLocation();
            points.add(new Centre(p.getWorld(), loc.getBlockX() >> 4, loc.getBlockZ() >> 4));
        }
        SkyBuilder builder = plugin.builder();
        // A short queue follows a moving player better than a long one that is already behind.
        int room = 32 - builder.waitingCount();
        for (Want w : around(points, plugin.settings().buildRadius, LANDING_RADIUS)) {
            if (room <= 0) return;
            if (builder.isBuilt(w.world, w.cx, w.cz) || builder.hasFailed(Pos.of(w.world, w.cx, w.cz))
                    || builder.isQueued(w.world, w.cx, w.cz)) continue;
            builder.request(w.world, w.cx, w.cz, SkyBuilder.Kind.BUILD, true);
            room--;
        }
    }

    // ------------------------------------------------------------------
    //  Players coming and going
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        if (phase == Phase.WARNING) {
            e.getPlayer().sendMessage(Component.text("Something is coming. " + time(secondsLeft) + " left.",
                    NamedTextColor.LIGHT_PURPLE));
        }
    }

    /** The darkness belongs to the two Overworlds. Don't take it along to the Nether or the End. */
    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) {
        if (plugin.partnerOf(e.getPlayer().getWorld()) == null) e.getPlayer().resetPlayerTime();
    }
}
