package dev.wasabi;

import dev.wasabi.alerts.AlertManager;
import dev.wasabi.api.WasabiAPI;
import dev.wasabi.api.WasabiProvider;
import dev.wasabi.checks.automation.AntiAFKCheck;
import dev.wasabi.checks.automation.AutoBotCheck;
import dev.wasabi.checks.automation.RepetitiveBehaviorCheck;
import dev.wasabi.checks.chat.ChatSpamCheck;
import dev.wasabi.checks.chat.ExcessiveCommandsCheck;
import dev.wasabi.checks.chat.MessageFloodingCheck;
import dev.wasabi.checks.combat.AimAssistCheck;
import dev.wasabi.checks.combat.AutoClickerCheck;
import dev.wasabi.checks.combat.HitboxCheck;
import dev.wasabi.checks.combat.InvalidAttackCheck;
import dev.wasabi.checks.combat.KillAuraCheck;
import dev.wasabi.checks.combat.MultiAuraCheck;
import dev.wasabi.checks.combat.ReachCheck;
import dev.wasabi.checks.combat.RotationCheck;
import dev.wasabi.checks.combat.ThroughWallCheck;
import dev.wasabi.checks.combat.VelocityCheck;
import dev.wasabi.checks.inventory.FastClickCheck;
import dev.wasabi.checks.inventory.ImpossibleEntityInteractionsCheck;
import dev.wasabi.checks.inventory.InstantEatCheck;
import dev.wasabi.checks.inventory.InvalidInventoryActionsCheck;
import dev.wasabi.checks.inventory.InventoryMoveCheck;
import dev.wasabi.checks.movement.AirMovementCheck;
import dev.wasabi.checks.movement.FlyCheck;
import dev.wasabi.checks.movement.GroundSpoofCheck;
import dev.wasabi.checks.movement.InvalidMovementCheck;
import dev.wasabi.checks.movement.JesusCheck;
import dev.wasabi.checks.movement.MotionCheck;
import dev.wasabi.checks.movement.NoClipCheck;
import dev.wasabi.checks.movement.SpeedCheck;
import dev.wasabi.checks.movement.StepCheck;
import dev.wasabi.checks.movement.TimerCheck;
import dev.wasabi.checks.movement.VehicleMovementCheck;
import dev.wasabi.checks.packet.BadPacketsCheck;
import dev.wasabi.checks.packet.CrashExploitsCheck;
import dev.wasabi.checks.packet.InvalidPositionCheck;
import dev.wasabi.checks.packet.InvalidRotationCheck;
import dev.wasabi.checks.packet.PacketFloodCheck;
import dev.wasabi.checks.packet.PingSpoofCheck;
import dev.wasabi.checks.packet.SkinBlinkerCheck;
import dev.wasabi.checks.packet.TimerManipulationCheck;
import dev.wasabi.checks.protection.GameModeAbuseCheck;
import dev.wasabi.checks.protection.InvalidWorldInteractionCheck;
import dev.wasabi.checks.protection.XrayCheck;
import dev.wasabi.checks.world.FastBreakCheck;
import dev.wasabi.checks.world.FastPlaceCheck;
import dev.wasabi.checks.world.ImpossibleBlockPlacementCheck;
import dev.wasabi.checks.world.InvalidBlockInteractionCheck;
import dev.wasabi.checks.world.NukerCheck;
import dev.wasabi.checks.world.PhaseCheck;
import dev.wasabi.checks.world.ScaffoldCheck;
import dev.wasabi.commands.WasabiCommand;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.DetectionManager;
import dev.wasabi.gui.GuiManager;
import dev.wasabi.logging.WasabiLogger;
import dev.wasabi.moderation.ModerationManager;
import dev.wasabi.moderation.ReplayManager;
import dev.wasabi.alerts.StaffHud;
import dev.wasabi.packet.NMS;
import dev.wasabi.packet.PacketInjector;
import dev.wasabi.packet.PacketProcessor;
import dev.wasabi.player.PlayerData;
import dev.wasabi.player.PlayerDataManager;
import dev.wasabi.prediction.EntityTracker;
import dev.wasabi.prediction.PredictionEngine;
import dev.wasabi.prediction.WorldTracker;
import dev.wasabi.punishment.BanManager;
import dev.wasabi.punishment.BroadcastManager;
import dev.wasabi.punishment.KickAnimator;
import dev.wasabi.punishment.PunishmentManager;
import dev.wasabi.storage.BanRecord;
import dev.wasabi.storage.SQLiteStorage;
import dev.wasabi.storage.Storage;
import dev.wasabi.storage.StorageManager;
import dev.wasabi.storage.YamlStorage;
import dev.wasabi.util.Text;
import dev.wasabi.util.TpsMonitor;
import dev.wasabi.violation.TrustManager;
import dev.wasabi.violation.ViolationManager;
import dev.wasabi.webhook.WebhookManager;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Wasabi anticheat for Spigot 1.8.8 / Minecraft 1.8.9. Plain Java, no external dependencies at runtime
 * (the SQLite JDBC driver is part of the Spigot server jar).
 */
public final class Wasabi extends JavaPlugin {

    private WasabiConfig configuration;
    private WasabiLogger log;
    private StorageManager storage;
    private TpsMonitor tps;
    private WorldTracker worldTracker;
    private EntityTracker entityTracker;
    private PredictionEngine engine;
    private PlayerDataManager players;
    private DetectionManager detection;
    private ViolationManager violations;
    private TrustManager trust;
    private AlertManager alerts;
    private PunishmentManager punishments;
    private BanManager bans;
    private KickAnimator kicks;
    private BroadcastManager broadcasts;
    private WebhookManager webhooks;
    private ModerationManager moderation;
    private ReplayManager replays;
    private StaffHud hud;
    private dev.wasabi.moderation.BotManager bots;
    private dev.wasabi.moderation.VanishManager vanish;
    private dev.wasabi.moderation.StaffModeManager staffMode;
    private dev.wasabi.moderation.ReportManager reports;
    private dev.wasabi.alerts.StaffPrefs prefs;
    private dev.wasabi.punishment.AutoMod autoMod;
    private dev.wasabi.gui.StaffHub hub;
    private dev.wasabi.punishment.CombatMitigation mitigation;
    private dev.wasabi.punishment.BanWaveManager banWaves;
    private int tickCounter;
    private GuiManager gui;
    private PacketInjector injector;
    private WasabiAPI api;
    private final List<BukkitTask> tasks = new ArrayList<BukkitTask>();
    private dev.wasabi.ml.CombatData combatData;
    private dev.wasabi.evidence.EvidenceManager evidence;
    private dev.wasabi.moderation.FightInspector inspector;
    private dev.wasabi.calibration.Calibration calibration;
    private dev.wasabi.fingerprint.FingerprintRegistry fingerprints;
    private boolean packetsAvailable;

    @Override
    public void onEnable() {
        long start = System.currentTimeMillis();
        if (!new File(getDataFolder(), "config.yml").exists()) saveDefaultConfig();
        configuration = new WasabiConfig(new File(getDataFolder(), "config.yml"));
        List<String> problems = configuration.load(getResource("config.yml"));
        log = new WasabiLogger(getLogger(), getDataFolder());
        log.start();
        applyLoggerConfig();
        for (String p : problems) log.config(p);

        if (!startStorage()) {
            getLogger().severe("Wasabi could not start any storage backend. Disabling to avoid running without ban enforcement.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        tps = new TpsMonitor();
        tps.start(this);
        worldTracker = new WorldTracker();
        entityTracker = new EntityTracker();
        engine = new PredictionEngine(worldTracker, entityTracker);
        applyEngineConfig();
        violations = new ViolationManager(this);
        trust = new TrustManager(this);
        alerts = new AlertManager(this);
        webhooks = new WebhookManager(this);
        webhooks.start();
        log.setErrorHook(new WasabiLogger.ErrorHook() {
            @Override
            public void onError(String context, Throwable t) {
                webhooks.onError(context, t);
            }
        });
        kicks = new KickAnimator(this);
        broadcasts = new BroadcastManager(this);
        punishments = new PunishmentManager(this);
        bans = new BanManager(this);
        moderation = new ModerationManager(this);
        replays = new ReplayManager(this);
        hud = new StaffHud(this);
        bots = new dev.wasabi.moderation.BotManager(this);
        vanish = new dev.wasabi.moderation.VanishManager(this);
        staffMode = new dev.wasabi.moderation.StaffModeManager(this);
        reports = new dev.wasabi.moderation.ReportManager(this);
        reports.load();
        prefs = new dev.wasabi.alerts.StaffPrefs(this);
        prefs.load();
        autoMod = new dev.wasabi.punishment.AutoMod(this);
        hub = new dev.wasabi.gui.StaffHub(this);
        mitigation = new dev.wasabi.punishment.CombatMitigation(this);
        banWaves = new dev.wasabi.punishment.BanWaveManager(this);
        banWaves.load();
        detection = new DetectionManager(this);
        players = new PlayerDataManager(this);
        gui = new GuiManager(this);

        if (!loadPersistentState()) {
            getLogger().severe("Wasabi could not load bans from storage. Disabling to avoid letting banned players join.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        calibration = new dev.wasabi.calibration.Calibration(this);
        calibration.start();
        combatData = new dev.wasabi.ml.CombatData(this);
        combatData.start();
        evidence = new dev.wasabi.evidence.EvidenceManager(this);
        evidence.start();
        inspector = new dev.wasabi.moderation.FightInspector(this);
        fingerprints = new dev.wasabi.fingerprint.FingerprintRegistry(this);
        fingerprints.start();
        registerBuiltInChecks();

        try {
            NMS.init();
            injector = new PacketInjector(log, new PacketProcessor(this));
            packetsAvailable = true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.error("Packet layer unavailable (unsupported server version " + NMS.getVersion() + "?). "
                    + "Only Bukkit event based checks and moderation features will work", e);
            packetsAvailable = false;
        }

        getServer().getPluginManager().registerEvents(worldTracker, this);
        getServer().getPluginManager().registerEvents(players, this);
        getServer().getPluginManager().registerEvents(detection, this);
        getServer().getPluginManager().registerEvents(bans, this);
        getServer().getPluginManager().registerEvents(moderation, this);
        getServer().getPluginManager().registerEvents(gui, this);
        getServer().getPluginManager().registerEvents(mitigation, this);
        getServer().getPluginManager().registerEvents(vanish, this);
        getServer().getPluginManager().registerEvents(staffMode, this);
        getServer().getPluginManager().registerEvents(reports, this);
        getServer().getPluginManager().registerEvents(new dev.wasabi.gui.Menu.Clicks(this), this);
        getServer().getPluginManager().registerEvents(replays, this);

        WasabiCommand command = new WasabiCommand(this);
        for (String name : new String[]{"wasabi", "freeze", "thaw", "vanish", "staff", "report", "reports"}) {
            PluginCommand pc = getCommand(name);
            if (pc == null) {
                log.warn("Command /" + name + " missing from plugin.yml");
                continue;
            }
            pc.setExecutor(command);
            pc.setTabCompleter(command);
        }

        api = new WasabiAPI(this);
        WasabiProvider.set(api);
        getServer().getServicesManager().register(WasabiAPI.class, api, this, ServicePriority.Normal);

        startTasks();

        // players already online (/reload or late load)
        for (Player p : getServer().getOnlinePlayers()) {
            players.create(p);
            moderation.onJoinFrozen(p);
        }

        reportAntiXray();
        banner();
        getLogger().info("Wasabi enabled in " + (System.currentTimeMillis() - start) + "ms: " + detection.getChecks().size()
                + " checks, storage=" + storage.getStorage().getName() + ", mode=" + (configuration.alertsOnly() ? "alerts-only" : "enforcement")
                + ", packets=" + (packetsAvailable ? "on" : "UNAVAILABLE"));
    }

    /** The startup banner in the console (plain ASCII so every console renders it). */
    private void banner() {
        boolean npc = dev.wasabi.packet.Npc.available();
        String g = "\u00a72", a = "\u00a7a", d = "\u00a78", f = "\u00a7f";
        String[] art = {
                " __        __            _     _ ",
                " \\ \\      / /_ _ ___  __ _| |__ (_)",
                "  \\ \\ /\\ / / _` / __|/ _` | '_ \\| |",
                "   \\ V  V / (_| \\__ \\ (_| | |_) | |",
                "    \\_/\\_/ \\__,_|___/\\__,_|_.__/|_|"};
        org.bukkit.command.CommandSender c = getServer().getConsoleSender();
        c.sendMessage("");
        for (String l : art) c.sendMessage(g + l);
        c.sendMessage(d + "  " + f + "Wasabi Anticheat " + a + "v" + getDescription().getVersion() + d + " | " + f
                + detection.getChecks().size() + " checks" + d + " | " + f + "packets " + (packetsAvailable ? a + "on" : "\u00a78\u00a7mOFF")
                + d + " | " + f + "replays & bot tests " + (npc ? a + "on" : "\u00a78\u00a7mOFF"));
        if (!npc) log.warn("Replays and bot tests are unavailable: " + dev.wasabi.packet.Npc.failure());
        c.sendMessage("");
    }

    @Override
    public void onDisable() {
        for (BukkitTask t : tasks) t.cancel();
        tasks.clear();
        if (tps != null) tps.stop();
        if (kicks != null) kicks.finishAll();
        if (replays != null) replays.stopAll();
        if (bots != null) bots.stopAll();
        if (staffMode != null) staffMode.disableAll();
        if (moderation != null) moderation.restoreAll();
        if (vanish != null) vanish.unvanishAll();
        if (gui != null) gui.closeAll();
        if (injector != null) injector.uninjectAll();
        if (combatData != null) combatData.stop();
        if (evidence != null) evidence.stop();
        if (inspector != null) inspector.stopAll();
        if (calibration != null) calibration.stop();
        if (fingerprints != null) fingerprints.stop();
        if (players != null) players.saveAll();
        if (api != null) {
            getServer().getServicesManager().unregister(WasabiAPI.class, api);
            WasabiProvider.set(null);
        }
        if (webhooks != null) webhooks.stop();
        if (storage != null) storage.shutdown();
        if (log != null) log.stop();
    }

    private boolean startStorage() {
        String type = configuration.str("storage.type", "sqlite").toLowerCase(Locale.ROOT);
        File dir = getDataFolder();
        if (!type.equals("yaml")) {
            String file = configuration.str("storage.sqlite.file", "wasabi.db");
            StorageManager sm = new StorageManager(this, log, new SQLiteStorage(new File(dir, file)));
            try {
                sm.init();
                storage = sm;
            } catch (Exception e) {
                log.error("SQLite storage failed to start; falling back to YAML storage", e);
                sm.shutdown();
            }
        }
        if (storage == null) {
            StorageManager sm = new StorageManager(this, log, new YamlStorage(new File(dir, "data")));
            try {
                sm.init();
                storage = sm;
            } catch (Exception e) {
                log.error("YAML storage failed to start", e);
                sm.shutdown();
                return false;
            }
        }
        storage.setFailureNotifier(new java.util.function.Consumer<String>() {
            @Override
            public void accept(String message) {
                if (alerts != null) alerts.staffMessage(configuration.prefix() + Text.color("&2" + message), true);
            }
        });
        return true;
    }

    /** Loads bans and frozen players synchronously (bounded wait) so they are enforced from the first login. */
    private boolean loadPersistentState() {
        try {
            List<BanRecord> active = storage.callBlocking(new java.util.concurrent.Callable<List<BanRecord>>() {
                @Override
                public List<BanRecord> call() throws Exception {
                    return storage.getStorage().loadActiveBans();
                }
            }, 30);
            bans.load(active);
            Set<UUID> frozen = storage.callBlocking(new java.util.concurrent.Callable<Set<UUID>>() {
                @Override
                public Set<UUID> call() throws Exception {
                    return storage.getStorage().loadFrozen();
                }
            }, 30);
            moderation.load(frozen);
            getLogger().info("Loaded " + active.size() + " active bans and " + frozen.size() + " frozen players.");
            return true;
        } catch (Exception e) {
            log.error("Loading persistent state", e);
            return false;
        }
    }

    private void registerBuiltInChecks() {
        Check[] builtIn = {
                new SpeedCheck(), new FlyCheck(), new NoClipCheck(), new JesusCheck(), new StepCheck(), new TimerCheck(),
                new InvalidMovementCheck(), new AirMovementCheck(), new MotionCheck(), new GroundSpoofCheck(),
                new VehicleMovementCheck(),
                new KillAuraCheck(), new ReachCheck(), new AutoClickerCheck(), new HitboxCheck(), new MultiAuraCheck(),
                new AimAssistCheck(), new dev.wasabi.checks.combat.AuraBotCheck(), new dev.wasabi.checks.combat.AimLockCheck(), new dev.wasabi.checks.combat.AimSmoothCheck(), new dev.wasabi.checks.combat.FastBowCheck(),
                new dev.wasabi.checks.movement.SprintCheck(), new dev.wasabi.checks.packet.BlinkCheck(),
                new dev.wasabi.checks.combat.CriticalsCheck(), new dev.wasabi.checks.combat.CombatModelCheck(), new dev.wasabi.checks.combat.AimCheck(), new dev.wasabi.checks.movement.NoSlowCheck(), new dev.wasabi.checks.packet.DisablerCheck(),
                new dev.wasabi.checks.inventory.AutoHealCheck(), new dev.wasabi.checks.inventory.ChestStealerCheck(), new RotationCheck(), new VelocityCheck(), new InvalidAttackCheck(), new ThroughWallCheck(),
                new FastBreakCheck(), new NukerCheck(), new ScaffoldCheck(), new FastPlaceCheck(), new PhaseCheck(),
                new InvalidBlockInteractionCheck(), new ImpossibleBlockPlacementCheck(),
                new BadPacketsCheck(), new PingSpoofCheck(), new PacketFloodCheck(), new InvalidRotationCheck(),
                new InvalidPositionCheck(), new TimerManipulationCheck(), new CrashExploitsCheck(), new SkinBlinkerCheck(),
                new FastClickCheck(), new InstantEatCheck(), new InventoryMoveCheck(), new InvalidInventoryActionsCheck(),
                new ImpossibleEntityInteractionsCheck(),
                new ChatSpamCheck(), new MessageFloodingCheck(), new ExcessiveCommandsCheck(),
                new AutoBotCheck(), new AntiAFKCheck(), new RepetitiveBehaviorCheck(),
                new XrayCheck(), new GameModeAbuseCheck(), new InvalidWorldInteractionCheck()
        };
        for (Check c : builtIn) detection.register(c);
    }

    private void startTasks() {
        // every tick: world / entity snapshots for the packet threads, player state sync, flag processing
        tasks.add(getServer().getScheduler().runTaskTimer(this, new Runnable() {
            @Override
            public void run() {
                try {
                    worldTracker.tick(getServer().getOnlinePlayers());
                    entityTracker.tick(getServer().getOnlinePlayers());
                    players.tick();
                    detection.tick();
                    moderation.tick();
                    bots.tick();
                    if (++tickCounter % 5 == 0) hud.tick();
                    if (tickCounter % 20 == 0) {
                        banWaves.tick();
                        vanish.tick();
                        autoMod.tick();
                    }
                } catch (RuntimeException e) {
                    log.error("Main tick", e);
                }
            }
        }, 1L, 1L));
        tasks.add(getServer().getScheduler().runTaskTimer(this, new Runnable() {
            @Override
            public void run() {
                try {
                    violations.decayTick();
                } catch (RuntimeException e) {
                    log.error("Violation decay", e);
                }
            }
        }, 20L, 20L));
        long save = Math.max(5, configuration.integer("storage.save-interval", 60)) * 20L;
        tasks.add(getServer().getScheduler().runTaskTimer(this, new Runnable() {
            @Override
            public void run() {
                storage.flush();
                for (PlayerData d : players.all()) players.save(d, false);
            }
        }, save, save));
        if (packetsAvailable) {
            long interval = Math.max(1, configuration.integer("performance.transaction-interval-ticks", 1));
            tasks.add(getServer().getScheduler().runTaskTimer(this, new Runnable() {
                @Override
                public void run() {
                    sendTransactions();
                }
            }, interval, interval));
        }
    }

    /**
     * One transaction per interval to every injected player. It is queued after the entity movement packets of the
     * last tick, so its reply proves the client has those positions; it carries the time of the entity snapshot
     * taken this tick (transaction-confirmed lag compensation). The id is allocated on the connection's event loop
     * so ids reach the client in allocation order.
     */
    private void sendTransactions() {
        final long now = System.currentTimeMillis();
        long last = entityTracker.lastTick();
        final long snapshot = now - last < 100 ? last : 0;
        for (final PlayerData d : players.all()) {
            final Object channel = d.getChannel();
            if (channel == null || d.quit) continue;
            try {
                injector.runOnLoop(channel, new Runnable() {
                    @Override
                    public void run() {
                        try {
                            short id = d.nextTransactionId(now, snapshot);
                            injector.writeAndFlush(channel, NMS.newTransaction(0, id, false));
                        } catch (ReflectiveOperationException | RuntimeException e) {
                            log.error("Sending transaction to " + d.getName(), e);
                        }
                    }
                });
            } catch (ReflectiveOperationException | RuntimeException e) {
                log.error("Scheduling a transaction for " + d.getName(), e);
            }
        }
    }

    private void reportAntiXray() {
        try {
            org.bukkit.configuration.file.YamlConfiguration spigot = spigotConfig();
            if (spigot == null) {
                log.info("Could not read spigot.yml; skipping the anti-xray configuration report.");
                return;
            }
            boolean enabled = spigot.getBoolean("world-settings.default.anti-xray.enabled", false);
            if (!enabled) {
                log.info("Spigot anti-xray (spigot.yml world-settings.default.anti-xray.enabled) is OFF. Wasabi's Xray "
                        + "check only analyses mining statistics; enable Spigot's engine to actually hide ores.");
            } else {
                log.info("Spigot anti-xray is enabled (engine-mode " + spigot.getInt("world-settings.default.anti-xray.engine-mode", 1) + ").");
            }
        } catch (RuntimeException e) {
            log.error("Reading Spigot anti-xray settings", e);
        }
    }

    /**
     * spigot.yml. Paper 1.8.8's spigot().getConfig() returns bukkit.yml, so getSpigotConfig() (Paper) is preferred,
     * then the file itself, then spigot().getConfig() (Spigot, where it is correct).
     */
    private org.bukkit.configuration.file.YamlConfiguration spigotConfig() {
        Object spigot = getServer().spigot();
        try {
            java.lang.reflect.Method m = spigot.getClass().getMethod("getSpigotConfig");
            m.setAccessible(true); // declared on an anonymous CraftServer inner class
            Object c = m.invoke(spigot);
            if (c instanceof org.bukkit.configuration.file.YamlConfiguration) return (org.bukkit.configuration.file.YamlConfiguration) c;
        } catch (NoSuchMethodException e) {
            // plain Spigot: no separate accessor
        } catch (ReflectiveOperationException e) {
            log.warn("getSpigotConfig() failed, reading spigot.yml directly: " + e);
        }
        java.io.File file = new java.io.File("spigot.yml");
        if (file.isFile()) return org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file);
        return getServer().spigot().getConfig();
    }

    private void applyLoggerConfig() {
        log.configure(configuration.bool("logging.flags", true), configuration.bool("logging.punishments", true),
                configuration.bool("logging.staff-actions", true), configuration.bool("logging.errors", true),
                configuration.bool("logging.config", true), configuration.lng("logging.max-file-size-mb", 10));
    }

    private void applyEngineConfig() {
        engine.configure(configuration.integer("movement.join-grace-ticks", 60),
                configuration.lng("movement.uncertainty-base-ms", 150),
                configuration.num("movement.resync-threshold", 0.1),
                configuration.num("movement.entity-push-tolerance", 0.08));
        worldTracker.configure(configuration.integer("performance.world-cache-radius", 1),
                configuration.lng("performance.world-cache-refresh-ms", 5000));
        entityTracker.configure(configuration.num("performance.entity-track-range", 8.0));
    }

    /**
     * Reloads config.yml safely: the new file is parsed and validated first; on success every subsystem picks up
     * its new values, on a parse failure the previous configuration stays active.
     * @return the validation problems (empty when the reload was clean)
     */
    public List<String> reload() {
        InputStream def = getResource("config.yml");
        List<String> problems = configuration.load(def);
        applyLoggerConfig();
        applyEngineConfig();
        detection.reloadSettings();
        for (String p : problems) log.config(p);
        if (problems.isEmpty()) log.configInfo("Configuration reloaded");
        else log.config("Configuration reloaded with " + problems.size() + " problem(s)");
        return problems;
    }

    public WasabiConfig getConfiguration() { return configuration; }
    public WasabiLogger getLog() { return log; }
    public StorageManager getStorage() { return storage; }
    public TpsMonitor getTps() { return tps; }
    public WorldTracker getWorldTracker() { return worldTracker; }
    public EntityTracker getEntityTracker() { return entityTracker; }
    public dev.wasabi.ml.CombatData getCombatData() { return combatData; }
    public dev.wasabi.evidence.EvidenceManager getEvidence() { return evidence; }
    public dev.wasabi.moderation.FightInspector getInspector() { return inspector; }
    public dev.wasabi.calibration.Calibration getCalibration() { return calibration; }
    public dev.wasabi.fingerprint.FingerprintRegistry getFingerprints() { return fingerprints; }
    public PredictionEngine getEngine() { return engine; }
    public PlayerDataManager getPlayers() { return players; }
    public DetectionManager getDetection() { return detection; }
    public ViolationManager getViolations() { return violations; }
    public TrustManager getTrust() { return trust; }
    public AlertManager getAlerts() { return alerts; }
    public PunishmentManager getPunishments() { return punishments; }
    public BanManager getBans() { return bans; }
    public KickAnimator getKicks() { return kicks; }
    public BroadcastManager getBroadcasts() { return broadcasts; }
    public WebhookManager getWebhooks() { return webhooks; }
    public ModerationManager getModeration() { return moderation; }

    public ReplayManager getReplays() { return replays; }

    public StaffHud getHud() { return hud; }

    public dev.wasabi.moderation.BotManager getBots() { return bots; }

    public dev.wasabi.moderation.VanishManager getVanish() { return vanish; }

    public dev.wasabi.moderation.StaffModeManager getStaffMode() { return staffMode; }

    public dev.wasabi.moderation.ReportManager getReports() { return reports; }

    public dev.wasabi.alerts.StaffPrefs getPrefs() { return prefs; }

    public dev.wasabi.punishment.AutoMod getAutoMod() { return autoMod; }

    public dev.wasabi.gui.StaffHub getHub() { return hub; }

    public dev.wasabi.punishment.CombatMitigation getMitigation() { return mitigation; }

    public dev.wasabi.punishment.BanWaveManager getBanWaves() { return banWaves; }
    public GuiManager getGui() { return gui; }
    public PacketInjector getInjector() { return injector; }
    public boolean isPacketLayerAvailable() { return packetsAvailable; }
    public WasabiAPI getApi() { return api; }
}
