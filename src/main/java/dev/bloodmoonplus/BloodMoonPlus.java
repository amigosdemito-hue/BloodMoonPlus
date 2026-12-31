package dev.bloodmoonplus;

import dev.bloodmoonplus.config.WorldConfigRegistry;
import dev.bloodmoonplus.i18n.LocaleManager;
import dev.bloodmoonplus.integration.discord.DiscordNotifier;
import dev.bloodmoonplus.integration.mythic.MythicBridge;
import dev.bloodmoonplus.placeholder.PlaceholderSnapshotService;
import dev.bloodmoonplus.stats.StatisticsStore;
import dev.bloodmoonplus.survivor.SurvivorManager;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

public final class BloodMoonPlus extends JavaPlugin {
    private Messages messages;
    DimensionalLoot rewards;
    private org.bukkit.configuration.file.YamlConfiguration dimensions;
    org.bukkit.configuration.ConfigurationSection profile(Dimension d) {
        return dimensions.getConfigurationSection(d.key);
    }
    Progression progress;
    Mutations mutations;
    private LocaleManager locales;
    private WorldConfigRegistry worldConfigs;
    private PlaceholderSnapshotService snapshots;
    private StatisticsStore stats;
    private SurvivorManager survivors;
    private MythicBridge mythic;
    private DiscordNotifier discord;
    private DataStore data;
    private ItemFactory items;
    private LootManager loot;
    private EventManager events;
    private BossManager bosses;
    private ScheduleManager schedule;

    @Override
    public void onEnable() {
        Keys.init(this);
        saveDefaultConfig();
        for (String f : new String[]{"items.yml", "loot.yml", "bosses.yml", "dimensions.yml", "dimensional-loot.yml"}) {
            if (!new File(getDataFolder(), f).exists()) saveResource(f, false);
        }
        // Copia de seguridad de las configs de contenido antes de que la puesta al día de
        // 1.0.3 las reescriba: el admin puede volver atrás copiando el .bak.
        for (String f : new String[]{"items.yml", "bosses.yml"}) {
            File cfg = new File(getDataFolder(), f);
            File bak = new File(getDataFolder(), f + ".bak");
            if (cfg.exists() && !bak.exists()) {
                try {
                    java.nio.file.Files.copy(cfg.toPath(), bak.toPath());
                } catch (java.io.IOException ex) {
                    getLogger().warning("No se pudo crear " + bak.getName() + ": " + ex.getMessage());
                }
            }
        }
        // Puesta al día del lore de items.yml SIN borrar el archivo: los servidores que ya lo
        // tenían se quedaban con las descripciones viejas (y el tooltip ancho) para siempre,
        // porque el plugin nunca sobrescribe el archivo del admin. Va antes de crear los
        // managers para que ItemFactory cargue ya el lore fusionado.
        ContentUpdater.run(this);
        // Lo mismo con config.yml: añade SOLO las claves nuevas (cleanup, discord, items...) a
        // los archivos antiguos, sin tocar lo que el admin ya ajustó y con copia previa.
        ConfigUpdater.run(this);
        locales = new LocaleManager(this);
        locales.init();
        worldConfigs = new WorldConfigRegistry(this);
        worldConfigs.init();
        stats = new StatisticsStore(this);
        stats.load();
        messages = new Messages(this, locales);
        data = new DataStore(this);
        items = new ItemFactory(this);
        loot = new LootManager(this);
        events = new EventManager(this);
        bosses = new BossManager(this);
        schedule = new ScheduleManager(this);
        snapshots = new PlaceholderSnapshotService(this, stats);
        survivors = new SurvivorManager(this);
        mythic = new MythicBridge(this);
        discord = new DiscordNotifier(this);
        progress = new Progression(this);
        mutations = new Mutations(this);
        reloadAll();
        Bukkit.getPluginManager().registerEvents(progress, this);
        Bukkit.getPluginManager().registerEvents(mutations, this);
        Bukkit.getScheduler().runTaskTimer(this, events::drain, 1L, 1L);

        // Orden de tareas: eventos y boss antes que los snapshots para garantizar que los
        // placeholders lean un estado coherente.
        Bukkit.getScheduler().runTaskTimer(this, () -> { schedule.tick(); events.tick(); }, 40L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, () -> bosses.tick(), 40L, 10L);
        Bukkit.getScheduler().runTaskTimer(this, () -> snapshots.publish(), 40L, 10L);
        Bukkit.getScheduler().runTaskTimer(this, () -> data.flushIfDirty(), 200L, 200L);

        BloodMoonCommand exec = new BloodMoonCommand(this);
        PluginCommand luna = getCommand("luna");
        if (luna != null) {
            luna.setExecutor(exec);
            luna.setTabCompleter(exec);
        }
        Bukkit.getPluginManager().registerEvents(new EventListener(this), this);
        // Blindaje de los objetos de la Luna (grindstone, yunque, herrería) y puesta al día
        // de los que ya tienen los jugadores al entrar.
        Bukkit.getPluginManager().registerEvents(new ItemProtection(this), this);

        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            new PapiHook(this).register();
            getLogger().info("PlaceholderAPI enlazado (%bloodmoon_...%).");
        }

        Bukkit.getScheduler().runTaskLater(this, () -> events.resume(), 100L);
    }

    @Override
    public void onDisable() {
        if (progress != null) progress.close();
        if (events != null) events.shutdown();
        if (data != null) data.saveNow();
        if (stats != null) stats.saveNow();
    }

    /** Recarga la configuración IN SITU: cada manager conserva su instancia y su estado
     *  vivo (sesiones del evento, jefes, horarios, listeners ya registrados).
     *
     *  IMPORTANTE: aquí NO se deben crear instancias nuevas de los managers. Antes había
     *  un reassign() que recreaba EventManager/ScheduleManager/etc. DESPUÉS de recargarlos,
     *  dejando al activo con los campos por defecto de Java (lock-night=false,
     *  horde.enabled=false, mobs vacío, difficulty.max=0 → dificultad x0.1 y schedule
     *  deshabilitado): el evento no hacía noche, no spawneaba hordas y no arrancaba por
     *  horario. Los managers ya implementan reload() con lo que necesitan. */
    public void reloadAll() {
        // Valida el catálogo antes de descartar las tablas activas al recargar.
        var baseItems = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "items.yml"));
        var baseLoot = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "loot.yml"));
        var catalog = DimensionalLoot.load(this);
        catalog.validateBase(baseItems, baseLoot);
        rewards = catalog;
        reloadConfig();
        worldConfigs.reload();
        // messages.reload() ya recarga los locales; llamarlo aquí otra vez duplicaba la carga.
        messages.reload();
        // loot ANTES que items: items.reload() valida las rarezas contra loot.yml y necesita
        // las rarezas ya cargadas para no avisar en falso en el primer arranque.
        loot.reload(baseLoot);
        items.reload(baseItems);
        dimensions = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                new File(getDataFolder(), "dimensions.yml"));
        for (Dimension d : Dimension.values()) {
            if (d != Dimension.SURFACE && profile(d) == null)
                getLogger().warning("dimensions.yml: falta " + d.key + ". Se omiten sus hordas y jefes.");
        }
        bosses.reload();
        events.reload();
        loot.indexChances();
        schedule.reload();
        discord.reload();
    }

    /** Escala una estadística con la dificultad: 1 + (dif - 1) * factor configurado en difficulty.scaling.<clave>. */
    public double scaled(double diff, String key) {
        return Math.max(0.05, 1 + (diff - 1) * getConfig().getDouble("difficulty.scaling." + key, 0));
    }

    public Messages messages() { return messages; }
    public LocaleManager locales() { return locales; }
    public WorldConfigRegistry worldConfigs() { return worldConfigs; }
    public PlaceholderSnapshotService snapshots() { return snapshots; }
    public StatisticsStore stats() { return stats; }
    public SurvivorManager survivors() { return survivors; }
    public MythicBridge mythic() { return mythic; }
    public DiscordNotifier discord() { return discord; }
    public DataStore data() { return data; }
    public ItemFactory items() { return items; }
    public LootManager loot() { return loot; }
    public EventManager events() { return events; }
    public BossManager bosses() { return bosses; }
    public ScheduleManager schedule() { return schedule; }
}
