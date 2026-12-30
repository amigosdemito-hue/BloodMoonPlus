package dev.bloodmoonplus;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.Difficulty;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Sesiones de Luna de Sangre por mundo: inicio/fin, hordas, dificultad, barra de tiempo y recompensas. */
public final class EventManager {

    public static final class Session {
        public final World world;
        public final long startMs;
        public long endMs;
        public double difficulty;
        final BossBar bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        public final Set<UUID> dead = new HashSet<>();
        /** Murió al menos una vez: descalifica de supervivientes/estadísticas, pero NO
         *  deja de recibir hordas (dead solo marca mientras está muerto y se limpia al reaparecer). */
        public final Set<UUID> died = new HashSet<>();
        /** Abandonó el mundo del evento a mitad del evento. Lo usa
         *  SurvivorRewards.DisqualifyOnWorldLeave para descalificar de la recompensa. */
        public final Set<UUID> leftWorld = new HashSet<>();
        public final Set<UUID> participants = new HashSet<>();
        /** Primera vez que cada jugador participó: tiempo real de participación. */
        final Participation activity = new Participation();
        public boolean idle(UUID id) { return activity.inactive.contains(id); }
        public final Map<UUID, Long> joinedAtMs = new HashMap<>();
        public final Map<UUID, Integer> kills = new HashMap<>();
        final List<BossManager.Pending> pendingBosses = new ArrayList<>();
        /** Jefes cuyo horario ya venció y esperan a la próxima oleada, donde se invocan con su
         *  hueco reservado en el pozo. */
        final List<String> dueBosses = new ArrayList<>();
        /** Mobs de la Luna vivos en este mundo (horda + esbirros de jefe). Es lo que suma al pozo
         *  compartido de horde.max-alive-total; los jefes NO, que tienen cupo propio. Lo
         *  resincroniza countHordeAlive cada ~2 s. */
        final Map<UUID, Long> lastHeal = new HashMap<>();
        final Map<UUID, Long> absent = new HashMap<>();
        int aliveTotal;
        /** Dificultad original del mundo, para restaurarla al terminar si fue forzada. */
        Difficulty originalDifficulty;
        long lastWaveMs;
        /** Número de oleadas generadas (informativo): el tamaño ya NO escala con él. */
        boolean includeLateDimensions;
        int waveCount = 0;
        final Map<UUID, Long> waterSince = new HashMap<>();
        long lastWaterCheck;
        /** Última vez que se anunció un spawn de horda (para no spamear). */
        long lastHordeAnnounceMs = 0;
        /** Última vez que se reprodujo un trueno ambiental aleatorio. */
        long lastAmbientThunderMs = 0;
        /** Hasta cuándo dura la tormenta del evento especial (0 = ninguna). Sin esto el
         *  tick apagaba la tormenta en el mismo tick en que se encendía. */
        long stormUntilMs = 0;
        /** Muertes de JUGADORES durante el evento (eventos de muerte, no jugadores únicos).
         *  Ojo: s.kills son los MOBS matados por jugadores, que es otra cosa. */
        public int deathCount = 0;
        /** Jefes derrotados en este mundo durante el evento (para placeholders). */
        public int bossesDefeated = 0;
        /** Ya se pagaron las recompensas de jefe de este evento (Boss.Rewards.RewardOnce). */
        boolean bossRewardGiven = false;
        /** Última vez que se disparó un evento especial EN ESTE mundo. */
        long lastSpecialEventMs = 0;
        /** Últimas veces que se reprodujo cada ambiente / se pintó la niebla. Sin esto las
         *  comprobaciones "now/1000 % N == 0" se cumplían durante todo un segundo (20 ticks),
         *  así que el sonido y las partículas salían 20 veces seguidas. */
        long lastAmbientCaveMs = 0, lastHeartbeatMs = 0, lastFogMs = 0;
        /** Última pasada de limpieza de basura (flechas, tridentes, loot viejo). */
        long lastCleanupMs = 0;
        /** Último jefe derrotado en este mundo (para el histórico de estadísticas). */
        String lastBossName = "";
        String lastBossType = "NONE";

        /** Participantes que nunca murieron. Contarlo así evita resultados negativos. */
        public long survivors() {
            long n = 0;
            for (UUID id : participants) if (!died.contains(id)) n++;
            return n;
        }

        Session(World world, long startMs, long endMs, double difficulty) {
            this.world = world;
            this.startMs = startMs;
            this.endMs = endMs;
            this.difficulty = difficulty;
        }
    }

    /** display llega ya parseado desde reload(): antes cada mob de cada oleada volvía a pasar su
     *  nombre por MiniMessage (y por el conversor de códigos legacy) al spawnear. */
    record MobDef(EntityType type, double weight, double health, double damage, double speed, Component display,
                  Map<EquipmentSlot, Material> equipment, double equipChance, String table) {}

    private static final int[] DY = {0, 1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6, 7, -7, 8, -8};

    /** Suelos sobre los que un mob de la horda no debe aparecer. Antes se comprobaba con
     *  toString().contains(...) por cada bloque candidato de cada búsqueda de spawn. */
    private static final Set<Material> UNSAFE_GROUND = EnumSet.of(Material.LAVA, Material.FIRE,
            Material.SOUL_FIRE, Material.MAGMA_BLOCK, Material.SWEET_BERRY_BUSH, Material.POWDER_SNOW,
            Material.CACTUS);

    private final BloodMoonPlus plugin;
    /** Una sesión por mundo (clave = nombre del mundo), todas las de un mismo evento
     *  arrancan y terminan juntas: es lo que hace que el evento sea GLOBAL. */
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Map<Dimension,List<MobDef>> rosters = new EnumMap<>(Dimension.class);
    private List<MobDef> roster(World world) { return rosters.get(Dimension.of(world)); }
    /** Mobs de la horda vivos POR JUGADOR (clave = UUID del dueño), esbirros incluidos y jefes
     *  excluidos (tienen cupo propio). Es el cupo
     *  real del evento: lo ajustan spawn/onHordeMobKilled y lo reconstruye countHordeAlive desde
     *  las entidades del mundo cada ~2 s, así que una oleada no necesita recorrer entidades. */
    private final Map<UUID, Integer> aliveByPlayer = new HashMap<>();
    /** Mundos cuyo evento ya terminó (o cuyo mundo se descargó a mitad) y en los que puede quedar
     *  horda en chunks SIN cargar. removeTagged() solo ve entidades de chunks cargados, así que los
     *  mobs de una zona descargada sobrevivían al final del evento y volvían a atacar al pasar por
     *  allí, ya sin Luna de Sangre. El guardia de ChunkLoadEvent los borra en cuanto cargan. */
    private final Set<String> sweepWorlds = new HashSet<>();

    private boolean hordeEnabled;
    /** event.global: el evento cubre TODOS los mundos cargados, no solo los de la lista. */
    private boolean globalMode = true;
    private double waveInterval, minDist, maxDist, firstWaveDelay;
    private int waveMaxSize;
    private long waterDelay;
    private double waterDamage;
    /** baseSize = mobs por jugador en la 1ª oleada; maxPerPlayer = techo individual dentro del
     *  pozo; maxAliveTotal = pozo compartido por todos los mundos con evento activo. */
    private int baseSize, maxPerPlayer, maxAliveTotal;
    /** Cuota mínima deseada, siempre sujeta a ambos límites. */
    private int minPerWave;
    private boolean reqArmor, lockNight, clearWeather, removeOnEnd, rewardOnStop;
    private int reqPieces;
    private List<String> reqMaterials = List.of();
    private long nightTime, endTime;
    private double maxMult;
    private List<String> cmdStart = List.of(), cmdEnd = List.of(), cmdSurvivor = List.of();
    private String survivorTable, defaultTable;
    private boolean keepVanilla;
    private boolean forceDifficulty;
    private boolean protectTerrain;
    private boolean blockWitherSpawn;
    /** Limpieza de basura del evento (cleanup.*): proyectiles de los mobs y loot viejo en el suelo. */
    private boolean cleanupEnabled, cleanupProjectiles, cleanupItems;
    private int cleanupIntervalSeconds, projectileMaxAgeSeconds, maxProjectilesPerWorld, itemMinAgeSeconds;

    EventManager(BloodMoonPlus plugin) { this.plugin = plugin; }

    void reload() {
        FileConfiguration c = plugin.getConfig();
        hordeEnabled = c.getBoolean("horde.enabled", true);
        waveInterval = c.getDouble("horde.interval-seconds", 18);
        baseSize = c.getInt("horde.base-size", 16);
        waveMaxSize = Math.max(1, c.getInt("horde.wave-max-size", 16));
        maxAliveTotal = Math.max(1, c.getInt("horde.max-alive-total", 1000));
        maxPerPlayer = Math.max(1, c.getInt("horde.max-alive-per-player", 40));
        minPerWave = Math.max(1, c.getInt("horde.min-per-player-wave", 2));
        minDist = Math.clamp(c.getDouble("horde.spawn-distance.min", 3), 1.5, 3);
        maxDist = Math.clamp(c.getDouble("horde.spawn-distance.max", 4), minDist + .5, 4);
        waterDelay = Math.max(1, c.getInt("horde.water-lightning.interval-seconds", 3)) * 1000L;
        waterDamage = c.getDouble("horde.water-lightning.damage", 12);
        firstWaveDelay = c.getDouble("event.first-wave-delay-seconds", 10);
        reqArmor = c.getBoolean("horde.require-armor.enabled", false);
        reqPieces = c.getInt("horde.require-armor.min-pieces", 1);
        reqMaterials = c.getStringList("horde.require-armor.materials");
        lockNight = c.getBoolean("event.lock-night", true);
        nightTime = c.getLong("event.night-time-ticks", 18000);
        endTime = c.getLong("event.end-time-ticks", 23000);
        clearWeather = c.getBoolean("event.clear-weather", true);
        removeOnEnd = c.getBoolean("event.remove-mobs-on-end", true);
        // Con el borrado desactivado no se barre nada, ni siquiera los restos ya apuntados.
        if (!removeOnEnd) sweepWorlds.clear();
        forceDifficulty = c.getBoolean("event.force-difficulty", true);
        protectTerrain = c.getBoolean("event.protect-terrain", true);
        blockWitherSpawn = c.getBoolean("event.block-wither-spawn", true);
        cleanupEnabled = c.getBoolean("cleanup.enabled", true);
        cleanupIntervalSeconds = Math.max(5, c.getInt("cleanup.interval-seconds", 45));
        cleanupProjectiles = c.getBoolean("cleanup.projectiles", true);
        projectileMaxAgeSeconds = Math.max(2, c.getInt("cleanup.projectile-max-age-seconds", 20));
        maxProjectilesPerWorld = Math.max(10, c.getInt("cleanup.max-projectiles-per-world", 150));
        cleanupItems = c.getBoolean("cleanup.items", true);
        itemMinAgeSeconds = Math.max(0, c.getInt("cleanup.item-min-age-seconds", 90));
        rewardOnStop = c.getBoolean("event.reward-on-stop", false);
        cmdStart = c.getStringList("event.commands-on-start");
        cmdEnd = c.getStringList("event.commands-on-end");
        cmdSurvivor = c.getStringList("event.survivor-commands");
        maxMult = c.getDouble("difficulty.max", 10);
        survivorTable = c.getString("loot.survivor-table", "survivors");
        defaultTable = c.getString("loot.default-table", "mob_horde");
        if (plugin.rewards.tables.contains(defaultTable)) defaultTable = "mob_horde";
        if (plugin.rewards.tables.contains(survivorTable)) survivorTable = "survivors";
        globalMode = c.getBoolean("event.global", true);
        keepVanilla = c.getBoolean("loot.keep-vanilla-drops", false);

        for (Dimension d : Dimension.values()) {
            var section = d == Dimension.SURFACE ? c.getConfigurationSection("horde") : plugin.profile(d);
            List<MobDef> list = new ArrayList<>();
            if (section != null) readMobs(section, d, list);
            rosters.put(d, List.copyOf(list));
        }
    }

    private void readMobs(ConfigurationSection section, Dimension dimension, List<MobDef> mobs) {
        for (Map<?, ?> m : section.getMapList("mobs")) {
            EntityType type;
            try {
                type = EntityType.valueOf(Util.str(m, "type", "ZOMBIE").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("horde.mobs: tipo inválido " + m.get("type"));
                continue;
            }
            if (!dimension.accepts(type)) {
                plugin.getLogger().warning("dimensions.yml: se omite " + type + " en " + dimension.title);
                continue;
            }
            String name = Util.str(m, "name", null);
            mobs.add(new MobDef(type, Util.num(m, "weight", 1), Util.num(m, "health", 0),
                    Util.num(m, "damage-multiplier", 1), Util.num(m, "speed-multiplier", 1),
                    name == null ? null : Util.mini(name), parseEquipment(m.get("equipment")),
                    Util.num(m, "equipment-chance", 1), plugin.rewards.mob(dimension, type.name(), name,
                            Util.str(m, "loot-table", null))));
        }
    }

    static Map<EquipmentSlot, Material> parseEquipment(Object o) {
        Map<EquipmentSlot, Material> out = new EnumMap<>(EquipmentSlot.class);
        if (!(o instanceof Map<?, ?> map)) return out;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            EquipmentSlot slot = switch (e.getKey().toString().toLowerCase(Locale.ROOT)) {
                case "main-hand", "hand" -> EquipmentSlot.HAND;
                case "off-hand" -> EquipmentSlot.OFF_HAND;
                case "head", "helmet" -> EquipmentSlot.HEAD;
                case "chest", "chestplate" -> EquipmentSlot.CHEST;
                case "legs", "leggings" -> EquipmentSlot.LEGS;
                case "feet", "boots" -> EquipmentSlot.FEET;
                default -> null;
            };
            Material mat = Material.matchMaterial(e.getValue().toString());
            if (slot != null && mat != null) out.put(slot, mat);
        }
        return out;
    }

    public boolean keepVanillaDrops() { return keepVanilla; }

    public String defaultTable() { return defaultTable; }

    Set<String> mobTables() {
        Set<String> ids = new HashSet<>();
        ids.add(defaultTable);
        for (var roster : rosters.values())
            for (var mob : roster) if (mob.table() != null) ids.add(mob.table());
        for (String id : plugin.rewards.tables.getKeys(false))
            if (id.startsWith("end_mob_") || id.startsWith("nether_mob_")) ids.add(id);
        return ids;
    }

    /** Si true, solo el jefe de la Luna (Wither etiquetado) puede aparecer; el resto se bloquea. */
    public boolean blockWitherSpawn() { return blockWitherSpawn; }

    /** Si true, las explosiones de los mobs de la horda no rompen bloques (el jefe sí puede). */
    public boolean protectTerrain() { return protectTerrain; }

    /** Sesión de UN mundo concreto: hordas, jefes y barra viven en su propio mundo. */
    public Session session(World w) { return w == null ? null : sessions.get(w.getName()); }

    public boolean isActive(World w) { return w != null && sessions.containsKey(w.getName()); }

    /** Sesión "principal" para placeholders/estado: todas comparten inicio, fin y dificultad. */
    public Session globalSession() { return sessions.isEmpty() ? null : sessions.values().iterator().next(); }

    public Collection<Session> sessions() { return sessions.values(); }

    public int activeWorlds() { return sessions.size(); }

    /** event.global activo: el evento se lanza en todos los mundos cargados. */
    public boolean isGlobalMode() { return globalMode; }

    /** Mundos donde debe arrancar el evento cuando no se especifica una lista. */
    public List<World> defaultWorlds() {
        List<World> out = new ArrayList<>();
        if (globalMode) {
            out.addAll(Bukkit.getWorlds());
        } else {
            for (String wn : plugin.getConfig().getStringList("worlds")) {
                World w = Bukkit.getWorld(wn);
                if (w != null) out.add(w);
            }
        }
        return out;
    }

    /** Mundos sin reloj propio: Paper 26.2+ lanza IllegalArgumentException en World.setTime. */
    private final Set<String> worldsWithoutClock = new HashSet<>();

    /** Fija la hora del mundo SIN romper el tick si el mundo no tiene reloj propio
     *  (Paper 26.2+: Nether/End u otros mundos sin ciclo de día). Se recuerda por mundo
     *  para no reintentar cada segundo ni ensuciar la consola. Sin esta protección,
     *  la excepción abortaba startInternal y CORTABA tickSession ANTES de spawnWave,
     *  tickSpawns y los eventos especiales: por eso "no caían las hordas". */
    private void setWorldTime(World w, long time) {
        if (w == null || worldsWithoutClock.contains(w.getName())) return;
        // Nether/End no tienen ciclo de día: se marcan como "sin reloj" sin avisar. Antes se
        // intentaba igual y cada evento global (event.global: true) escupía un WARN en consola.
        if (w.getEnvironment() != World.Environment.NORMAL) {
            worldsWithoutClock.add(w.getName());
            return;
        }
        try {
            // setTime reenvía el paquete de la hora a todos los jugadores del mundo. Como el evento
            // vuelve a fijar la noche cada segundo, ese paquete salía 1 vez por segundo y jugador;
            // ahora solo cuando la hora se ha desviado más de ~30 s de juego del valor objetivo.
            long t = w.getTime();
            if (t < time || t > time + 600) w.setTime(time);
        } catch (IllegalArgumentException ex) {
            worldsWithoutClock.add(w.getName());
            plugin.getLogger().warning("No se puede fijar la hora en '" + w.getName()
                    + "': el mundo no tiene reloj propio en esta versión de Paper; la noche fija no aplica ahí.");
        }
    }

    // ------------------------------------------------------------------ inicio / fin

    /** Arranca el evento en una lista de mundos a la vez (evento global). El anuncio
     *  global se emite UNA sola vez, aunque arranquen varios mundos. */
    public boolean startIn(Collection<World> worlds, double diff, int minutes) {
        return startIn(worlds, diff, minutes, false);
    }

    boolean startIn(Collection<World> worlds, double diff, int minutes, boolean allWorlds) {
        if (worlds == null || worlds.isEmpty()) return false;
        // /luna disable vale para TODAS las vías (horario, /luna start, interval): sin esto la
        // agenda quedaba apagada pero un arranque manual seguía lanzando el evento.
        if (plugin.data().isDisabled()) return false;
        long now = System.currentTimeMillis();
        long endMs = now + Math.max(1, minutes) * 60_000L;
        List<String> started = new ArrayList<>();
        for (World w : worlds) {
            if (w == null) continue;
            if (startInternal(w, diff, now, endMs, false, started.isEmpty(), allWorlds && globalMode)) {
                started.add(w.getName());
            }
        }
        if (started.isEmpty()) return false;
        // Un único aviso de Discord para todo el lote. Con varios mundos el campo Mundo dice
        // "global", igual que el aviso de fin, en vez de mostrar solo el primero.
        plugin.discord().started(started.size() == 1 ? started.get(0) : "global", diff, minutes);
        return true;
    }

    // Al cargar una dimensión después de /luna start se conserva la hora de fin original.
    // Una orden manual para un solo mundo o una lista explícita nunca se expande.
    void attachDimension(World world) {
        if (isActive(world) || Dimension.of(world) == Dimension.SURFACE || plugin.data().isDisabled()) return;
        long now = System.currentTimeMillis();
        Session source = sessions.values().stream().filter(s -> s.includeLateDimensions && s.endMs > now)
                .max(Comparator.comparingLong(s -> s.startMs)).orElse(null);
        if (source == null) return;
        startInternal(world, source.difficulty, source.startMs, source.endMs, false, false, true);
    }

    private boolean startInternal(World w, double diff, long startMs, long endMs, boolean resumed, boolean announce, boolean global) {
        if (w == null || sessions.containsKey(w.getName())) return false;
        diff = Math.max(0.1, Math.min(maxMult, diff));
        Session s = new Session(w, startMs, endMs, diff);
        s.includeLateDimensions = global;
        boolean restored = resumed && SessionState.restore(
                plugin.data().read(y -> y.getConfigurationSection("active." + w.getName())), s);
        if (!restored) plugin.bosses().plan(s, resumed);
        // La primera oleada llega a firstWaveDelay segundos EXACTOS del arranque (no tras
        // firstWaveDelay + un intervalo completo como antes). Retrocedemos lastWaveMs un
        // intervalo para que el primer tick que supere el delay lance la horda de inmediato.
        double firstInterval = Math.max(4, waveInterval / plugin.scaled(diff, "spawn-speed"));
        s.lastWaveMs = startMs + (long) (firstWaveDelay * 1000) - (long) (firstInterval * 1000);
        sessions.put(w.getName(), s);
        // Evento nuevo en este mundo: lo que quedara apuntado para barrer ya no se toca.
        sweepWorlds.remove(w.getName());
        if (lockNight) setWorldTime(w, nightTime);
        if (clearWeather && Dimension.of(w) == Dimension.SURFACE) { w.setStorm(false); w.setThundering(false); }

        // En Pacífico no se pueden spawnear monstruos: se sube la dificultad durante el evento
        if (forceDifficulty && w.getDifficulty() == Difficulty.PEACEFUL) {
            s.originalDifficulty = Difficulty.PEACEFUL;
            w.setDifficulty(Difficulty.EASY);
            plugin.getLogger().info("Dificultad de '" + w.getName() + "' subida a EASY durante el evento (estaba en Pacífico).");
        }

        plugin.data().saveActive(s);

        // La protección se aplica a las entidades del evento sin modificar gamerules.

        if (!resumed) {
            long minutes = Math.max(1, (endMs - startMs) / 60_000L);
            String d = Util.fmt(diff);
            // Una sola línea por fase en consola: el resto son anuncios de chat para los jugadores.
            plugin.getLogger().info("Luna de Sangre iniciada en '" + w.getName() + "' (x" + d + ", " + minutes + " min).");
            // Trueno ambiental (sin lluvia): clear-weather manda, así que con el cielo limpio
            // configurado no se fuerza la tormenta.
            if (!clearWeather && Dimension.of(w) == Dimension.SURFACE) w.setThundering(true);
            Component title = plugin.messages().get("event.title", "difficulty", d);
            Component sub = plugin.messages().get("event.subtitle", "difficulty", d);
            for (Player p : w.getPlayers()) {
                p.showTitle(Title.title(title, sub, Title.Times.times(Duration.ofMillis(500), Duration.ofSeconds(4), Duration.ofSeconds(1))));
                p.playSound(p.getLocation(), Sound.ENTITY_WITHER_SPAWN, 1f, 0.5f);
                p.playSound(p.getLocation(), Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 1f, 0.6f);
                // Partículas rojas rodeando al jugador (niebla de sangre)
                if (particles()) p.spawnParticle(org.bukkit.Particle.DUST, p.getLocation().add(0, 1, 0), 30, 1.5, 1.5, 1.5, 0.05,
                        new org.bukkit.Particle.DustOptions(org.bukkit.Color.fromRGB(180, 0, 0), 1.8f));
                // Glowing rojo para que la niebla visual sea continua
                p.addPotionEffect(new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.GLOWING, 20 * 30, 0, false, false));
            }
            if (announce && plugin.messages().announce("event", false)) plugin.messages().all("event.start", "difficulty", d, "minutes", String.valueOf(minutes));
            // El aviso de Discord se manda una sola vez desde startIn(), cuando ya se sabe
            // cuántos mundos arrancaron de verdad.
            runCommands(cmdStart, w, null, diff);
            // Comandos por mundo (CommandsOnStart de <mundo>/config.yml). Eran leídos por
            // WorldConfig pero nunca ejecutados: la opción documentada no hacía nada.
            runCommands(plugin.worldConfigs().get(w.getName()).commandsOnStart(), w, null, diff);

            // Aviso de las reglas de muerte del mundo: estas dos traducciones existían en los
            // locales pero nunca se enviaban, así que el jugador descubría la pérdida de
            // inventario/experiencia al morir.
            var wc = plugin.worldConfigs().get(w.getName());
            for (Player p : w.getPlayers()) {
                if (wc.dyingLossesInventory()) plugin.messages().send(p, "dying-results-inventory-loss");
                if (wc.dyingLossesExperience()) plugin.messages().send(p, "dying-results-xp-loss");
            }
        }
        return true;
    }

    /** w == null detiene TODOS los mundos del evento (parada global). */
    public boolean stop(World w, boolean natural) {
        List<Session> toStop = new ArrayList<>();
        if (w == null) {
            toStop.addAll(sessions.values());
        } else {
            Session s = sessions.get(w.getName());
            if (s != null) toStop.add(s);
        }
        if (toStop.isEmpty()) return false;
        stopSessions(toStop, natural);
        return true;
    }

    /** Detiene varios mundos a la vez. Las estadísticas históricas se registran UNA sola vez
     *  con los totales agregados del grupo (todos arrancan y terminan juntos). */
    private void stopSessions(List<Session> toStop, boolean natural) {
        if (natural) recordHistory(toStop);
        for (Session s : toStop) {
            sessions.remove(s.world.getName());
            stopOne(s, natural);
        }
        // Un único aviso de Discord para la parada completa (natural o /luna stop), también
        // cuando cae más de un mundo a la vez.
        Session first = toStop.get(0);
        long minutes = Math.max(0, (System.currentTimeMillis() - first.startMs) / 60_000L);
        plugin.discord().ended(toStop.size() == 1 ? first.world.getName() : "global", natural, (int) minutes);
    }

    private void recordHistory(List<Session> group) {
        long durationSec = 0;
        var totals = SessionState.totals(group);
        String bossName = "", bossType = "NONE";
        for (Session s : group) {
            durationSec = Math.max(durationSec, Math.max(0, (s.endMs - s.startMs) / 1000));
            if (s.lastBossName != null && !s.lastBossName.isEmpty()) {
                bossName = s.lastBossName;
                bossType = s.lastBossType;
            }
        }
        String world = group.size() == 1 ? group.get(0).world.getName() : "global";
        plugin.stats().recordEventCompleted(world, durationSec, totals.deaths(), totals.uniqueDeaths(),
                totals.participants(), totals.survivors(), bossName, bossType);
    }

    private void stopOne(Session s, boolean natural) {
        plugin.getLogger().info("Luna de Sangre " + (natural ? "terminada" : "detenida") + " en '"
                + s.world.getName() + "'.");
        // La limpieza va primero: si algo de lo de abajo falla, los mobs ya no quedan sueltos.
        removeWorldMobs(s.world.getName());
        plugin.data().clearActive(s.world.getName());
        for (Player p : Bukkit.getOnlinePlayers()) p.hideBossBar(s.bar);
        // Jefes que quedaron en cola para una oleada que ya no va a llegar.
        s.dueBosses.clear();
        if (lockNight) setWorldTime(s.world, endTime);
        restoreDifficulty(s.world, s);
        if (clearWeather && Dimension.of(s.world) == Dimension.SURFACE && s.stormUntilMs > 0) {
            s.world.setThundering(false);
            s.world.setStorm(false);
        }

        queue.removeIf(batch -> batch.session == s);
        plugin.progress.finish(s, natural);
        if (natural || rewardOnStop) {
            // Primero el sistema de recompensas granular del SurvivorManager (deshabilitado por default en WorldConfig)
            var eligible = plugin.survivors().processRewards(s, natural);
            // Además, el sistema legacy de loot (tabla survivors) sigue funcionando
            if (!eligible.isEmpty()) giveSurvivorRewards(s, eligible);
        }

        if (plugin.messages().announce("event", false)) {
            plugin.messages().world(s.world, natural ? "event.end" : "event.stopped");
            if (!s.kills.isEmpty()) {
                List<Map.Entry<UUID, Integer>> top = new ArrayList<>(s.kills.entrySet());
                top.sort((a, b) -> b.getValue() - a.getValue());
                plugin.messages().world(s.world, "event.summary-header");
                for (int i = 0; i < Math.min(3, top.size()); i++) {
                    String name = Bukkit.getOfflinePlayer(top.get(i).getKey()).getName();
                    plugin.messages().world(s.world, "event.summary-line", "pos", String.valueOf(i + 1),
                            "player", name == null ? "?" : name, "kills", String.valueOf(top.get(i).getValue()));
                }
            }
        }
        runCommands(cmdEnd, s.world, null, s.difficulty);
        // Comandos por mundo (CommandsOnEnd), igual que los de inicio.
        runCommands(plugin.worldConfigs().get(s.world.getName()).commandsOnEnd(), s.world, null, s.difficulty);
    }

    /** Pasadas extra tras el final: un jefe puede tener esbirros en cola que nacen en el tick
     *  siguiente al borrado, y esos ya no los ve la limpieza inmediata. */
    private static final long[] SWEEP_DELAYS = {40L, 200L};

    /** Quita jefes y mobs etiquetados de un mundo y deja el mundo apuntado para el barrido de
     *  chunks: lo que estuviera en zonas descargadas se borra en cuanto se carguen. */
    private void removeWorldMobs(String worldName) {
        // Por nombre, no por objeto: una sesión puede guardar un World que ya no existe (mundo
        // recargado) y entonces removeAll(World) no encontraba a sus jefes.
        plugin.bosses().removeAll(worldName);
        World w = Bukkit.getWorld(worldName);
        // Basura del evento: flechas y tridentes de la horda y el loot que ya lleva su tiempo en
        // el suelo. Se retira SIEMPRE al acabar, aunque remove-mobs-on-end esté apagado, porque
        // solo existe por la Luna de Sangre. El barrido de chunks cubre las zonas descargadas.
        if (w != null && cleanupEnabled) cleanupDebris(w);
        // Los jefes se van siempre (barra y estado no deben sobrevivir al evento); la horda solo
        // si event.remove-mobs-on-end está activo, como estaba documentado. Sin esta guarda el
        // borrado inmediato ignoraba la opción y se llevaba los mobs igual.
        if (!removeOnEnd) return;
        if (w != null) removeTagged(w);
        sweepWorlds.add(worldName);
        for (long delay : SWEEP_DELAYS) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> sweep(worldName), delay);
        }
    }

    /** Pasada de limpieza de un mundo ya terminado; si arrancó un evento nuevo, no toca nada. */
    void sweep(String worldName) {
        World w = Bukkit.getWorld(worldName);
        if (w == null || session(w) != null || !removeOnEnd) return;
        // Una orden /luna boss posterior al cierre puede haber creado un jefe nuevo.
        removeTagged(w);
        // Segunda y tercera pasada: en esos segundos caen los últimos esbirros y el loot cruza
        // el umbral de edad, así que el mundo queda limpio de verdad.
        if (cleanupEnabled) cleanupDebris(w);
    }

    /** Barrido de basura del evento: proyectiles disparados por mobs de la Luna y loot del evento
     *  que lleva demasiado en el suelo. Deja una línea de consola solo si retiró algo. */
    private void cleanupDebris(World w) {
        int removed = 0;
        if (cleanupProjectiles) removed += purgeProjectiles(w);
        if (cleanupItems) removed += purgeLootItems(w);
        if (removed > 0) plugin.getLogger().info("Limpieza de la Luna en '" + w.getName() + "': "
                + removed + " entidades de basura retiradas (proyectiles y loot viejo).");
    }

    /** ¿Lo disparó un mob de la Luna? Se filtra por el tirador, así que una flecha de jugador
     *  nunca entra en la limpieza. */
    private static boolean isEventProjectile(Projectile pr) {
        return pr.getShooter() instanceof Entity shooter && isTagged(shooter);
    }

    /** ¿Es loot del evento? Solo LootManager.dropAt marca los Items que suelta un mob; lo que
     *  suelta un jugador no lleva la marca. */
    private static boolean isEventLoot(Item drop) {
        return drop.getPersistentDataContainer().has(Keys.DROP, PersistentDataType.BYTE);
    }

    /** Retira los proyectiles de los mobs de la Luna: flechas de esqueleto, stray y bogged,
     *  tridentes de ahogado, virotes de saqueador, bolas de fuego... Los del jugador NO se tocan
     *  (se filtra por el tirador). Se van las flechas clavadas al instante, las que superan
     *  cleanup.projectile-max-age-seconds y, si aún hay más de cleanup.max-projectiles-per-world,
     *  las más viejas. */
    private int purgeProjectiles(World w) {
        int removed = 0;
        List<Projectile> live = new ArrayList<>();
        long maxAge = projectileMaxAgeSeconds * 20L;
        for (Projectile pr : w.getEntitiesByClass(Projectile.class)) {
            if (!isEventProjectile(pr)) continue;
            boolean stuck = pr instanceof AbstractArrow arrow && arrow.isInBlock();
            if (stuck || pr.getTicksLived() > maxAge) {
                pr.remove();
                removed++;
            } else {
                live.add(pr);
            }
        }
        int over = live.size() - maxProjectilesPerWorld;
        if (over > 0) {
            live.sort(Comparator.comparingInt(Entity::getTicksLived).reversed());
            for (int i = 0; i < over; i++) {
                live.get(i).remove();
                removed++;
            }
        }
        return removed;
    }

    /** Retira del suelo el loot del evento (Items marcados en LootManager.dropAt) que lleva más de
     *  cleanup.item-min-age-seconds sin recogerse. Las rarezas altas van directas al inventario, así
     *  que aquí solo queda lo que de verdad se acumula; el loot de los jugadores no lleva la marca. */
    private int purgeLootItems(World w) {
        int removed = 0;
        long minAge = itemMinAgeSeconds * 20L;
        for (Item drop : w.getEntitiesByClass(Item.class)) {
            if (!isEventLoot(drop) || drop.getTicksLived() < minAge) continue;
            drop.remove();
            removed++;
        }
        return removed;
    }

    /** ¿Hay que borrar restos en este mundo? Lo consulta el guardia de ChunkLoadEvent; es una
     *  consulta barata (un Set), porque ChunkLoadEvent se dispara muchísimo. */
    public boolean needsSweep(World w) {
        return w != null && removeOnEnd && sweepWorlds.contains(w.getName()) && !sessions.containsKey(w.getName());
    }

    /** Borra los restos etiquetados de un chunk recién cargado en un mundo ya terminado. Se hace
     *  aquí y no en el listener para liberar también el cupo del dueño: removeTagged() limpia esas
     *  cuotas, y si este camino no lo hiciera el jugador seguiría con el cupo gastado en mobs que
     *  ya no existen hasta el siguiente resync. Un jefe vivo se respeta (lo gestiona BossManager).
     *  Devuelve cuántas entidades se borraron. */
    public int sweepChunk(Chunk chunk) {
        if (chunk == null) return 0;
        int n = 0;
        for (Entity ent : chunk.getEntities()) {
            // Basura del evento en el chunk: loot del evento en el suelo y proyectiles que disparó
            // un mob de la Luna. Así una zona que estaba descargada no devuelve flechas al cargar.
            if (ent instanceof Item drop) {
                if (cleanupItems && isEventLoot(drop)) { drop.remove(); n++; }
                continue;
            }
            if (ent instanceof Projectile pr) {
                if (cleanupProjectiles && isEventProjectile(pr)) { pr.remove(); n++; }
                continue;
            }
            if (!isTagged(ent)) continue;
            if (plugin.bosses().isBoss(ent)) continue;
            UUID owner = ownerOf(ent);
            if (owner != null) aliveByPlayer.computeIfPresent(owner, (id, v) -> v > 1 ? v - 1 : null);
            ent.remove();
            n++;
        }
        return n;
    }

    private void giveSurvivorRewards(Session s, List<Player> survivors) {
        for (Player p : survivors) {
            for (ItemStack it : plugin.loot().roll(survivorTable, p, s.difficulty, false)) plugin.loot().giveOrDrop(p, it);
            runCommands(cmdSurvivor, s.world, p, s.difficulty);
            p.sendMessage(plugin.messages().prefixed("event.survivors"));
        }
    }

    /** Ejecuta comandos de config. Soporta %world%/%player%/%difficulty% (lo documentado en
     *  worlds-template) y también {world}/{player}/{difficulty}. */
    void runCommands(List<String> cmds, World w, Player p, double diff) {
        String diffText = Util.fmt(diff);
        for (String c : cmds) {
            String cmd = c.replace("{world}", w.getName()).replace("%world%", w.getName())
                    .replace("{difficulty}", diffText).replace("%difficulty%", diffText);
            if (p != null) cmd = cmd.replace("{player}", p.getName()).replace("%player%", p.getName());
            else if (cmd.contains("{player}") || cmd.contains("%player%")) continue;
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        }
    }

    /** Se llama al reiniciar el servidor: retoma eventos que seguían activos y limpia mobs huérfanos.
     *  Las claves de data.yml son nombres de mundo, así que el evento SOBREVIVE al reinicio. */
    public void resume() {
        long now = System.currentTimeMillis();
        // Con la luna desactivada no se retoma nada: las sesiones que quedaron en data.yml se
        // dan por cerradas y sus mobs se barren, en vez de revivir el evento al reiniciar.
        boolean disabled = plugin.data().isDisabled();
        ConfigurationSection a = plugin.data().active();
        if (a != null) {
            for (String wn : new ArrayList<>(a.getKeys(false))) {
                World w = Bukkit.getWorld(wn);
                long end = a.getLong(wn + ".end");
                if (disabled || w == null || end <= now) {
                    restoreOriginal(w, SessionState.original(a.getConfigurationSection(wn)));
                    plugin.data().clearActive(wn);
                    // Evento que caducó mientras el servidor estaba apagado: sus mobs siguen
                    // guardados en chunks que se cargarán más tarde, así que hay que barrerlos.
                    if (removeOnEnd) sweepWorlds.add(wn);
                    continue;
                }
                if (startInternal(w, a.getDouble(wn + ".difficulty", 1), a.getLong(wn + ".start", now), end, true, false, a.getBoolean(wn + ".global",false))) {
                    plugin.getLogger().info("Evento retomado en '" + wn + "' (quedan " + Util.dur((end - now) / 1000) + ").");
                }
            }
        }
        // Limpieza de mobs huérfanos tras el reinicio: en TODOS los mundos que no tengan una
        // sesión retomada (antes solo se limpiaba si no había ninguna sesión viva, así que
        // con un evento global retomado los mobs viejos de los demás mundos quedaban sueltos).
        for (World world : Bukkit.getWorlds()) {
            if (sessions.containsKey(world.getName())) continue;
            removeTagged(world);
            // Los restos de eventos anteriores en chunks descargados también se borran al cargar.
            if (removeOnEnd) sweepWorlds.add(world.getName());
        }
    }

    /** Apagado del servidor: limpia mobs y barras pero conserva el estado en data.yml para retomar. */
    public void shutdown() {
        for (Session s : new ArrayList<>(sessions.values())) {
            plugin.data().saveActive(s);
            restoreDifficulty(s.world, s);
            for (Player p : Bukkit.getOnlinePlayers()) p.hideBossBar(s.bar);
            plugin.bosses().removeAll(s.world);
            removeTagged(s.world);
        }
        sessions.clear();
    }

    /** Restaura la dificultad original del mundo si fue forzada por el evento. */
    private void restoreDifficulty(World w, Session s) {
        restoreOriginal(w, s.originalDifficulty);
    }

    static void restoreOriginal(World w, Difficulty original) {
        if (w != null && original != null && w.getDifficulty() == Difficulty.EASY) w.setDifficulty(original);
    }

    // ------------------------------------------------------------------ tick

    public void tick() {
        long now = System.currentTimeMillis();
        if (sessions.isEmpty()) return;

        // Mundos cuyo evento ya terminó o que se descargaron: se retiran como grupo
        List<Session> ended = null;
        List<Session> orphan = null;
        for (Session s : sessions.values()) {
            if (Bukkit.getWorld(s.world.getName()) == null) {
                if (orphan == null) orphan = new ArrayList<>();
                orphan.add(s);
            } else if (now >= s.endMs
                    && !plugin.worldConfigs().get(s.world.getName()).permanentBloodMoon()) {
                // WorldPermanent: el evento no termina solo, solo se detiene con /luna stop.
                if (ended == null) ended = new ArrayList<>();
                ended.add(s);
            }
        }
        if (orphan != null) {
            for (Session s : orphan) {
                sessions.remove(s.world.getName());
                queue.removeIf(batch -> batch.session == s);
                plugin.progress.finish(s, false);
                plugin.data().clearActive(s.world.getName());
                // El mundo se descargó a mitad del evento y sus mobs quedaron guardados: en cuanto
                // el mundo vuelva, el barrido de chunks los borra (no hay sesión que los cubra).
                if (removeOnEnd) sweepWorlds.add(s.world.getName());
            }
        }
        if (ended != null) stopSessions(ended, true);

        // Una sesión por mundo: CADA mundo recibe su noche, su horda, su barra y sus partidas.
        // Un fallo en un mundo NO debe dejar sin tick al resto (matar el tick del scheduler
        // dejaba a los demás mundos sin noche, sin hordas y sin jefes).
        for (Session s : new ArrayList<>(sessions.values())) {
            try {
                tickSession(s, now);
            } catch (Exception ex) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "Error en el tick del evento del mundo '" + s.world.getName() + "': " + ex.getMessage(), ex);
            }
        }
    }

    private void tickSession(Session global, long now) {
        World w = global.world;
        if (Bukkit.getWorld(w.getName()) == null) return;
        // WorldPermanent: en lugar de dejar el evento "terminado" con la barra en 00:00,
        // se desliza el final minuto a minuto para que barra, placeholders y el guardado
        // de data.yml (retomar tras reiniciar) sigan siendo coherentes.
        if (now >= global.endMs && plugin.worldConfigs().get(w.getName()).permanentBloodMoon()) {
            global.endMs = now + 60_000L;
            plugin.data().saveActive(global);
        }

        // Una sola copia de la lista por tick: antes se pedía 6 veces (participantes, tres
        // sonidos ambientales, niebla y barra) y cada llamada recorre los jugadores del mundo.
        List<Player> players = w.getPlayers();
        for (Player p : players) {
            if (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE) {
                global.participants.add(p.getUniqueId());
                // Hora de entrada real (los placeholders y SurvivorRewards ya no usan la
                // duración total del evento como "participación").
                global.activity.sample(p, global, now, plugin.getConfig().getInt("invasion.afk-seconds", 180));
            }
        }
        plugin.progress.tick(global, now);
        updateBar(global, now);
        if (lockNight) setWorldTime(w, nightTime);
        // Ambiente cinematográfico reducido para servidores con mods y muchos jugadores:
        // se mantiene el ambiente pero se van los truenos/sonidos muy frecuentes y la niebla constante.
        // La tormenta del evento especial dura lo que marca stormUntilMs; el resto del
        // tiempo se mantiene el cielo despejado (clear-weather).
        // Solo se despeja el cielo si la config lo pide: con clear-weather: false el clima
        // natural del mundo sigue su curso y no se le corta la tormenta al jugador.
        if (clearWeather && Dimension.of(w) == Dimension.SURFACE && now > global.stormUntilMs) {
            if (w.hasStorm()) w.setStorm(false);
            if (w.isThundering()) w.setThundering(false);
        }
        // clear-weather: el cielo se queda limpio. Antes se forzaba la tormenta cada tick y la
        // opción no hacía nada (el jugador veía lluvia y rayos toda la noche).
        if (!clearWeather && Dimension.of(w) == Dimension.SURFACE && !w.isThundering()) w.setThundering(true);
        if (now - global.lastAmbientThunderMs > 40_000L + ThreadLocalRandom.current().nextInt(30_000)) {
            global.lastAmbientThunderMs = now;
            if (!players.isEmpty()) {
                Player rp = players.get(ThreadLocalRandom.current().nextInt(players.size()));
                rp.playSound(rp.getLocation(), org.bukkit.Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.4f, 0.35f);
            }
        }
        if (now - global.lastAmbientCaveMs >= 30_000L) {
            global.lastAmbientCaveMs = now;
            if (!players.isEmpty()) {
                Player rp = players.get(ThreadLocalRandom.current().nextInt(players.size()));
                rp.playSound(rp.getLocation(), org.bukkit.Sound.AMBIENT_CAVE, 0.35f, 0.45f);
            }
        }
        if (now - global.lastHeartbeatMs >= 40_000L) {
            global.lastHeartbeatMs = now;
            if (!players.isEmpty()) {
                Player rp = players.get(ThreadLocalRandom.current().nextInt(players.size()));
                rp.playSound(rp.getLocation(), org.bukkit.Sound.ENTITY_WARDEN_HEARTBEAT, 0.25f, 0.7f);
            }
        }
        // Niebla roja ligera cada 4 segundos en lugar de cada 2, y solo glow puntual.
        if (now - global.lastFogMs >= 4_000L) {
            global.lastFogMs = now;
            for (Player p : players) {
                if (particles()) p.spawnParticle(org.bukkit.Particle.DUST, p.getLocation().add(0, 0.5, 0), 6, 0.7, 0.35, 0.7, 0.02,
                        new org.bukkit.Particle.DustOptions(org.bukkit.Color.fromRGB(140, 0, 0), 0.9f));
                if (!p.hasPotionEffect(org.bukkit.potion.PotionEffectType.GLOWING)) {
                    p.addPotionEffect(new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.GLOWING, 20 * 10, 0, false, false));
                }
            }
        }

        // Limpieza periódica de basura: un esqueleto dispara ~1 flecha/s y, con 40 mobs vivos, el
        // mundo acaba con miles de entidades (las flechas clavadas ni siquiera desaparecen solas).
        if (cleanupEnabled && now - global.lastCleanupMs >= cleanupIntervalSeconds * 1000L) {
            global.lastCleanupMs = now;
            cleanupDebris(w);
        }

        if (hordeEnabled && waterDamage > 0 && now - global.lastWaterCheck >= 1000) {
            global.lastWaterCheck = now;
            checkWater(global, players, now);
        }
        plugin.bosses().tickSpawns(global, now);
        double interval = Math.max(4, waveInterval / plugin.scaled(global.difficulty, "spawn-speed"));
        if (now - global.lastWaveMs >= interval * 1000) {
            global.lastWaveMs = now;
            enqueue(global, null, true);
        }
        // Sin oleadas no había quien consumiera la cola de jefes: spawnQueuedBosses() solo se
        // llama desde spawnWave(), así que con horde.enabled: false (o sin mobs en
        // horde.mobs) los jefes programados en bosses.yml > spawns NUNCA aparecían. Con la
        // horda apagada se invocan en cuanto vence su horario.
        if ((!hordeEnabled || roster(w).isEmpty()) && hasEligiblePlayers(global)) spawnQueuedBosses(global);
        tickSpecialEvent(global, now);
    }

    /** Dispara un evento especial aleatorio cada 5-10 minutos, POR MUNDO.
     *  El temporizador vive en la sesión: antes era un campo único del manager y con evento
     *  global solo el primer mundo que tickeaba recibía eclipses, tormentas y niebla. */
    private void tickSpecialEvent(Session s, long now) {
        // Inicializar el temporizador al primer tick de ESTA sesión
        if (s.lastSpecialEventMs == 0) s.lastSpecialEventMs = now;
        long since = now - s.lastSpecialEventMs;
        // Próximo evento entre 5 y 10 minutos desde el último
        if (since < 5 * 60_000L) return;
        // Ventana de 5 a 10 minutos: probabilidad por segundo que crece con el tiempo
        // transcurrido. Antes era (since - 5 min) / 30 s, que llegaba a 1 (100%) a los
        // 30 segundos y disparaba los eventos especiales todos seguidos.
        // La integral de esta probabilidad lineal a lo largo de los 5 minutos vale 1:
        // el evento cae repartido de forma uniforme entre el minuto 5 y el 10.
        double p = Math.min(0.2, (since - 5 * 60_000L) / (5 * 60_000L) / 150.0);
        if (ThreadLocalRandom.current().nextDouble() < p) {
            s.lastSpecialEventMs = now;
            triggerRandomSpecial(s);
        }
    }

    private void triggerRandomSpecial(Session s) {
        int pick = ThreadLocalRandom.current().nextInt(4);
        World w = s.world;
        boolean sp = plugin.messages().announce("specials", false);
        switch (pick) {
            case 0 -> { // Eclipse: oscurecer el cielo
                setWorldTime(w, 18000);
                w.playSound(net.kyori.adventure.sound.Sound.sound(org.bukkit.Sound.ENTITY_ENDER_DRAGON_GROWL, net.kyori.adventure.sound.Sound.Source.MASTER, 1f, 0.6f));
                if (sp) plugin.messages().world(w, "special.eclipse");
            }
            case 1 -> { // Tormenta breve: 60 s (el tick la apaga cuando expira)
                s.stormUntilMs = System.currentTimeMillis() + 60_000L;
                if (Dimension.of(w) == Dimension.SURFACE) {
                    w.setStorm(true);
                    w.setThundering(true);
                }
                if (sp) plugin.messages().world(w, "special.storm");
            }
            case 2 -> { // Niebla densa
                for (Player p : w.getPlayers()) {
                    p.addPotionEffect(new org.bukkit.potion.PotionEffect(
                            org.bukkit.potion.PotionEffectType.BLINDNESS, 20 * 45, 0));
                }
                if (sp) plugin.messages().world(w, "special.fog");
            }
            case 3 -> { // Silencio: mobs no hacen sonido, jugadores escuchan solo su corazón
                w.playSound(net.kyori.adventure.sound.Sound.sound(org.bukkit.Sound.ENTITY_WARDEN_HEARTBEAT, net.kyori.adventure.sound.Sound.Source.MASTER, 1f, 1f));
                for (Player p : w.getPlayers()) {
                    p.addPotionEffect(new org.bukkit.potion.PotionEffect(
                            org.bukkit.potion.PotionEffectType.DARKNESS, 20 * 30, 0));
                }
                if (sp) plugin.messages().world(w, "special.silence");
            }
        }
    }

    /** ¿Ese jugador ya ve la barra? `BossBar.viewers()` no ofrece `contains()`, y volver a llamar a
     *  `showBossBar` reenvía el paquete aunque el jugador ya la tenga delante. */
    public static boolean barShows(BossBar bar, Player p) {
        for (Object a : bar.viewers()) if (a == p) return true;
        return false;
    }

    private void updateBar(Session s, long now) {
        long rem = s.endMs - now;
        float prog = (float) Math.max(0, Math.min(1, rem / (double) Math.max(1, s.endMs - s.startMs)));
        s.bar.progress(prog);
        s.bar.name(plugin.messages().get("event.bar", "time", Util.dur(rem / 1000), "difficulty", Util.fmt(s.difficulty)));
        // showBossBar es idempotente, pero cada llamada reenvó el paquete de la barra: con varios
        // jugadores y este tick cada segundo era un goteo constante de paquetes sin efecto real.
        for (Player p : s.world.getPlayers()) if (!barShows(s.bar, p)) p.showBossBar(s.bar);
    }

    // ------------------------------------------------------------------ hordas

    boolean eligible(Player p, Session s) {
        if (p.isDead() || s.dead.contains(p.getUniqueId())) return false;
        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) return false;
        if (!reqArmor) return true;
        int c = 0;
        for (ItemStack a : p.getInventory().getArmorContents()) {
            if (a == null) continue;
            String n = a.getType().name();
            for (String m : reqMaterials) if (n.startsWith(m.toUpperCase(Locale.ROOT) + "_")) { c++; break; }
        }
        return c >= reqPieces;
    }

    /** Verifica si hay al menos un jugador elegible en el mundo del evento. */
    boolean hasEligiblePlayers(Session s) {
        for (Player p : s.world.getPlayers()) {
            if (eligible(p, s)) return true;
        }
        return false;
    }

    /** ¿El pozo compartido está lleno? Lo consultan los esbirros de jefe antes de invocar, para
     *  no pasarse del techo ni siquiera entre dos resyncs. Los jefes no lo miran: son prioritarios. */
    public boolean poolFull() { return poolAlive() >= maxAliveTotal; }

    /** Suma al pozo un esbirro que no pasó por {@link #spawn}: la cría de SWARM la crea BossManager
     *  directamente con World#spawn. Así ocupa su hueco en el mismo instante en que aparece y no
     *  hay que esperar al resync de countHordeAlive. Un mundo sin sesión no suma nada. */
    public void countInPool(Entity mob, Player target) {
        if (mob == null) return;
        Session s = session(mob.getWorld());
        if (s != null) {
            s.aliveTotal++;
            mob.getPersistentDataContainer().set(Keys.OWNER, PersistentDataType.STRING, target.getUniqueId().toString());
            aliveByPlayer.merge(target.getUniqueId(), 1, Integer::sum);
        }
    }

    /** Mobs de la Luna vivos en TODOS los mundos con evento activo (horda + esbirros; los jefes
     *  tienen su cupo propio).
     *  Un mundo sin sesión no aporta nada: sus entidades no son del evento. */
    int poolAlive() {
        int n = 0;
        for (Session s : sessions.values()) n += s.aliveTotal;
        return n;
    }

    /** Elegibles de todos los mundos con evento: el pozo se reparte entre todos ellos para que
     *  ningún mundo ni jugador acapare el hueco. */
    int poolEligible() {
        int n = 0;
        for (Session s : sessions.values()) {
            for (Player p : s.world.getPlayers()) if (eligible(p, s)) n++;
        }
        return n;
    }

    /** Invoca los jefes que vencieron su horario. No compiten por el pozo de la horda: su cupo es
     *  propio y prioritario, así que un pozo lleno no los deja esperando turno. */
    private void spawnQueuedBosses(Session s) {
        if (s.dueBosses.isEmpty()) return;
        List<String> queue = new ArrayList<>(s.dueBosses);
        s.dueBosses.clear();
        // Un portal abierto tarde no debe soltar tres jefes a la vez.
        boolean spawned = false;
        for (String id : queue) {
            if (!plugin.bosses().belongs(id, s.world)) continue;
            if (spawned && Dimension.of(s.world) != Dimension.SURFACE) { s.dueBosses.add(id); continue; }
            if (plugin.bosses().spawn(s, id)) spawned = true;
            else s.dueBosses.add(id);
        }
        plugin.data().saveActive(s);
    }

    private final Deque<Batch> queue = new ArrayDeque<>();
    static final class Batch {
        final Session session;
        final UUID player;
        final int phase;
        int remaining;
        boolean started;
        private boolean groundStarted;

        boolean canIntercept(boolean noGround) {
            return !started && (phase != 10 || remaining > 1 || noGround);
        }

        boolean firstGround() {
            boolean first = !groundStarted;
            groundStarted = true;
            return first;
        }
        Location center;
        final Deque<CloseHorde.Spot> sites = new ArrayDeque<>();

        Batch(Session session, UUID player, int amount, int phase) {
            this.session = session;
            this.player = player;
            this.phase = phase;
            remaining = amount;
        }
    }

    String debug() {
        return String.format(Locale.ROOT, "TPS %.1f · %d/%d criaturas · %d lotes · %d intentos/tick · %d mundos",
                Bukkit.getTPS()[0], poolAlive(), maxAliveTotal, queue.size(), budget(), sessions.size());
    }

    private int budget() {
        return InvasionRules.budget(plugin.getConfig().getInt("invasion.spawns-per-tick", 16), Bukkit.getTPS()[0]);
    }

    boolean particles() {
        return Bukkit.getTPS()[0] >= plugin.getConfig().getDouble("invasion.particles-min-tps", 18);
    }

    boolean room(Player p) {
        return !poolFull() && aliveByPlayer.getOrDefault(p.getUniqueId(), 0) < maxPerPlayer;
    }

    // El comando dirigido conserva su resultado inmediato. Las oleadas completas van a la cola.
    public int spawnWave(Session s) { return enqueue(s, null, false); }
    public int spawnWave(Session s, Player only) { return enqueue(s, only, false); }

    private int enqueue(Session s, Player only, boolean automatic) {
        if (!hordeEnabled || roster(s.world).isEmpty()) return 0;
        List<Player> targets = new ArrayList<>();
        if (only != null) {
            if (!only.isOnline() || only.isDead() || !only.getWorld().equals(s.world)) return 0;
            targets.add(only);
        } else {
            for (Player p : s.world.getPlayers()) if (eligible(p, s)) targets.add(p);
        }
        if (targets.isEmpty()) return 0;
        int phase = 0;
        if (automatic) {
            spawnQueuedBosses(s);
            s.waveCount++;
            if (plugin.getConfig().getBoolean("invasion.special-waves", true))
                phase = InvasionRules.phase(s.waveCount);
            plugin.progress.wave(s, phase, targets);
        }
        int size = Math.max(1, Math.min(waveMaxSize,
                (int) Math.round(baseSize * plugin.scaled(s.difficulty, "horde-size"))));
        int free = maxAliveTotal - poolAlive();
        int eligible = Math.max(1, poolEligible());
        Collections.shuffle(targets);
        int queued = 0;
        for (Player p : targets) {
            int left = maxPerPlayer - aliveByPlayer.getOrDefault(p.getUniqueId(), 0);
            int amount = CloseHorde.quota(free, eligible, left, size, minPerWave);
            if (amount == 0) continue;
            Batch b = new Batch(s, p.getUniqueId(), amount, phase);
            if (only != null) return produce(b, p, amount);
            if (queue.size() >= maxAliveTotal) break;
            queue.addLast(b);
            queued += amount;
            free -= amount;
        }
        return queued;
    }

    void drain() {
        if (queue.isEmpty()) return;
        int tokens = budget();
        while (tokens > 0 && !queue.isEmpty()) {
            Batch b = queue.removeFirst();
            int take = Math.min(tokens, Math.min(4, b.remaining));
            tokens -= take;
            Session s = b.session;
            Player p = Bukkit.getPlayer(b.player);
            if (!hordeEnabled || session(s.world) != s || p == null || !p.getWorld().equals(s.world)
                    || !eligible(p, s) || !room(p)) continue;
            try {
                produce(b, p, take);
            } catch (RuntimeException err) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "No se pudo completar una horda en " + s.world.getName(), err);
                continue;
            }
            if (b.remaining > 0 && !b.sites.isEmpty()) queue.addLast(b);
        }
    }

    private int produce(Batch b, Player p, int limit) {
        Session s = b.session;
        Location here = p.getLocation();
        if (b.center == null || b.center.distanceSquared(here) > .25) {
            b.center = here;
            b.sites.clear();
            b.sites.addAll(nearbySites(here, wet(p)));
        }
        int made = 0;
        if (b.canIntercept(b.sites.isEmpty()) && plugin.getConfig().getBoolean("invasion.anti-shelter", true)
                && plugin.mutations.intercept(p, s, b.sites.isEmpty())) {
            b.started = true;
            b.remaining--;
            made++;
            limit--;
        }
        List<MobDef> mobs = roster(s.world);
        if (mobs.isEmpty()) { b.remaining = 0; return made; }
        Dimension dimension = Dimension.of(s.world);
        int checks = 0;
        while (limit > 0 && b.remaining > 0 && !b.sites.isEmpty() && room(p) && checks++ < 32) {
            Location loc = location(s.world, b.sites.removeFirst());
            double dx = loc.getX() - here.getX(), dz = loc.getZ() - here.getZ();
            double minimum = wet(p) ? 1.5 : minDist;
            if (dx*dx + dz*dz < minimum*minimum || loc.distanceSquared(here) > maxDist * maxDist || !drySite(s.world, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ())) continue;
            MobDef d = Util.pick(mobs, MobDef::weight);
            if (d == null) break;
            if (b.phase == 20) for (MobDef def : mobs) if (def.type() == dimension.assault) { d = def; break; }
            if (!fits(loc, d.type())) continue;
            limit--;
            LivingEntity mob = spawn(loc, d.type(), d.health(), d.damage(), d.speed(), d.display(),
                    d.equipment(), d.equipChance(), s.difficulty, d.table(), p);
            if (mob == null) continue;
            plugin.mutations.apply(mob, s, b.phase, b.firstGround());
            b.remaining--;
            made++;
            if (!b.started) {
                b.started = true;
                if (particles()) p.spawnParticle(Particle.DUST, loc, 8, .3, .4, .3, .05,
                        new Particle.DustOptions(switch (dimension) {
                            case NETHER -> org.bukkit.Color.ORANGE;
                            case END -> org.bukkit.Color.PURPLE;
                            case SURFACE -> org.bukkit.Color.RED;
                        }, 1.2f));
                long now = System.currentTimeMillis();
                if (now - s.lastHordeAnnounceMs >= 30000) {
                    s.lastHordeAnnounceMs = now;
                    s.world.strikeLightningEffect(loc);
                    if (plugin.messages().announce("horde", true))
                        plugin.messages().world(s.world, "event.horde-descending", "player", p.getName());
                }
            }
        }
        return made;
    }

    static boolean safeJump(Location site, EntityType type) {
        return drySite(site.getWorld(), site.getBlockX(), site.getBlockY(), site.getBlockZ()) && fits(site, type);
    }

    static boolean fits(Location loc, EntityType type) {
        int radius = type == EntityType.SPIDER || type == EntityType.HOGLIN ? 1 : 0;
        int height = type == EntityType.WITHER_SKELETON || type == EntityType.ENDERMAN ? 3 : 2;
        World w = loc.getWorld();
        if (loc.getBlockY() <= w.getMinHeight() || loc.getBlockY() + height > w.getMaxHeight()) return false;
        for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++) {
            int bx = loc.getBlockX() + x, bz = loc.getBlockZ() + z;
            if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return false;
            for (int dy = 0; dy < height; dy++)
                if (!clear(w.getBlockAt(bx, loc.getBlockY() + dy, bz))) return false;
        }
        double width = radius == 1 ? .71 : type == EntityType.SHULKER ? .5 : .42;
        return w.getNearbyEntities(loc.clone().add(0, height * .5, 0), width, height * .49, width,
                e -> e instanceof LivingEntity && !e.isDead()).isEmpty();
    }

    static boolean wet(Player p) {
        return p.isInWater() || p.getVehicle() instanceof org.bukkit.entity.Boat boat
                && (boat.isInWater() || boat.getLocation().subtract(0, .3, 0).getBlock().isLiquid());
    }

    private void checkWater(Session s, List<Player> players, long now) {
        Set<UUID> exposed = new HashSet<>();
        for (Player p : players) {
            if (!wet(p) || !eligible(p, s)) continue;
            Location here = p.getLocation();
            boolean hasShore = !nearbySites(here, true).isEmpty();
            UUID id = p.getUniqueId();
            if (!hasShore) {
                exposed.add(id);
                long remaining = waterDelay - (now - s.waterSince.getOrDefault(id, now));
                if (remaining > 0) p.sendActionBar(Util.mini("<red>⚡ Busca tierra firme · " + ((remaining + 999) / 1000) + " s"));
            }
            if (CloseHorde.strike(s.waterSince, id, !hasShore, now, waterDelay)) {
                // Efecto sin incendios ni daño colateral. El daño respeta las protecciones.
                s.world.strikeLightningEffect(here);
                p.damage(waterDamage);
            }
        }
        s.waterSince.keySet().retainAll(exposed);
    }

    private List<CloseHorde.Spot> nearbySites(Location c, boolean swimming) {
        World w = c.getWorld();
        return CloseHorde.sites(c.getX(), c.getY(), c.getZ(), minDist, maxDist, swimming,
                (x, y, z) -> drySite(w, x, y, z));
    }

    private static Location location(World world, CloseHorde.Spot site) {
        return new Location(world, site.x() + .5, site.y(), site.z() + .5);
    }

    Location nearPlayer(Player target) { return nearPlayer(target, EntityType.ZOMBIE); }

    Location nearPlayer(Player target, EntityType type) {
        List<CloseHorde.Spot> sites = nearbySites(target.getLocation(), wet(target));
        for (var site : sites) {
            Location loc = location(target.getWorld(), site);
            if (fits(loc, type)) return loc;
        }
        return null;
    }

    private static boolean drySite(World w, int x, int y, int z) {
        if (y <= w.getMinHeight() || y + 1 >= w.getMaxHeight() || !w.isChunkLoaded(x >> 4, z >> 4))
            return false;
        Block feet = w.getBlockAt(x, y, z);
        Block ground = feet.getRelative(BlockFace.DOWN);
        if (!ground.getType().isOccluding() || UNSAFE_GROUND.contains(ground.getType())
                || ground.getBlockData() instanceof org.bukkit.block.data.Waterlogged water && water.isWaterlogged())
            return false;
        return clear(feet) && clear(feet.getRelative(BlockFace.UP));
    }

    private static boolean clear(Block b) {
        Material type = b.getType();
        return type.isAir() || type == Material.SHORT_GRASS || type == Material.TALL_GRASS;
    }

    /** Mob de refuerzo (invocaciones de jefes): usa la definición de la horda si existe.
     *  Respeta el pozo: con el presupuesto lleno el jefe no invoca más, así los esbirros que ya
     *  tiene ocupan el techo hasta que muera. */
    public LivingEntity spawnMinion(Location loc, EntityType type, double diff, Player target) {
        if (poolFull()) return null;
        // Los esbirros también ocupan el techo del jugador: sin esto un jefe con SUMMON podía
        // añadir cientos de mobs por encima de los 40 aunque la horda ya estuviera a tope.
        if (target != null && aliveByPlayer.getOrDefault(target.getUniqueId(), 0) >= maxPerPlayer) return null;
        if (!Dimension.of(loc.getWorld()).accepts(type)) return null;
        for (MobDef d : roster(loc.getWorld())) {
            if (d.type() == type) {
                return spawn(loc, type, d.health(), d.damage(), d.speed(), d.display(), d.equipment(), d.equipChance(), diff, d.table(), target);
            }
        }
        return spawn(loc, type, 0, 1, 1, (Component) null, Map.of(), 1, diff, null, target);
    }

    /** Jefe del evento: parsea el nombre una vez y lo invoca con su cupo propio. Ni el techo de 40
     *  por jugador ni el pozo global lo frenan (es prioritario); sus esbirros, en cambio, nacen por
     *  spawnMinion y sí cuentan dentro de los 40. */
    public LivingEntity spawnBoss(Location loc, EntityType type, double health, double dmg, double speed, String name,
                                  Map<EquipmentSlot, Material> equip, double equipChance, double diff, String table, Player target) {
        return spawn(loc, type, health, dmg, speed, name == null ? null : Util.mini(name),
                equip, equipChance, diff, table, target, true);
    }

    public LivingEntity spawn(Location loc, EntityType type, double health, double dmg, double speed, Component display,
                              Map<EquipmentSlot, Material> equip, double equipChance, double diff, String table, Player target) {
        return spawn(loc, type, health, dmg, speed, display, equip, equipChance, diff, table, target, false);
    }

    private LivingEntity spawn(Location loc, EntityType type, double health, double dmg, double speed, Component display,
                               Map<EquipmentSlot, Material> equip, double equipChance, double diff, String table,
                               Player target, boolean boss) {
        // Techo duro del evento en el ÚNICO punto por el que nacen la horda y los esbirros (SUMMON
        // y SWARM). Los JEFES quedan fuera: tienen cupo propio y prioritario, así que ni el pozo ni
        // el techo de 40 los bloquean ni los descuentan.
        Session sess = session(loc.getWorld());
        if (!boss && sess != null && (poolFull() || target != null && !room(target))) return null;
        Entity ent;
        try {
            ent = loc.getWorld().spawnEntity(loc, type);
        } catch (IllegalStateException ex) {
            // En Pacífico no se puede spawnear monstruos. Si se fuerza dificultad no debería pasar;
            // si está desactivado, evitamos llenar la consola con el mismo warning cada oleada.
            if (ex.getMessage() == null || !ex.getMessage().contains("Peaceful")) {
                plugin.getLogger().warning("No se pudo spawnear " + type + ": " + ex.getMessage());
            }
            return null;
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("No se pudo spawnear " + type + ": " + ex.getMessage());
            return null;
        }
        if (!(ent instanceof LivingEntity le) || !le.isValid()) { ent.remove(); return null; }

        // Suma al pozo del evento solo si el mundo tiene una sesión: un mob invocado a mano fuera
        // de evento no consume presupuesto. El cupo del dueño se lleva aquí, en el punto de
        // spawn, para que los esbirros de un jefe también ocupen su hueco en el techo de 40.
        if (sess != null && !boss) {
            sess.aliveTotal++;
            if (target != null) aliveByPlayer.merge(target.getUniqueId(), 1, Integer::sum);
        }

        var pdc = le.getPersistentDataContainer();
        pdc.set(Keys.MOB, PersistentDataType.BYTE, (byte) 1);
        // Dueño del mob: con esta marca se cuenta el techo por jugador (max-alive-per-player).
        if (target != null) pdc.set(Keys.OWNER, PersistentDataType.STRING, target.getUniqueId().toString());
        // Etiqueta de scoreboard ADEMÁS del PDC: si vanilla convierte el mob (zombi → ahogado)
        // la entidad nueva puede perder el PDC, pero la etiqueta sobrevive al menos al evento
        // de transformación, que la vuelve a copiar.
        le.addScoreboardTag(HORDE_TAG);
        pdc.set(Keys.DIFF, PersistentDataType.DOUBLE, diff);
        pdc.set(Keys.SCALE, PersistentDataType.DOUBLE, dmg * plugin.scaled(diff, "damage"));
        if (table != null) pdc.set(Keys.TABLE, PersistentDataType.STRING, table);

        AttributeInstance hp = le.getAttribute(Attribute.MAX_HEALTH);
        if (hp != null) {
            double base = health > 0 ? health : hp.getBaseValue();
            double v = Math.min(1024, base * plugin.scaled(diff, "health"));
            hp.setBaseValue(v);
            le.setHealth(Math.min(v, hp.getValue()));
        }
        AttributeInstance sp = le.getAttribute(Attribute.MOVEMENT_SPEED);
        if (sp != null) sp.setBaseValue(sp.getBaseValue() * speed * plugin.scaled(diff, "speed"));

        if (display != null) {
            // El Component llega ya parseado desde reload(): antes cada mob repetía el MiniMessage.
            // Sin setCustomNameVisible el nombre configurado en horde.mobs nunca se veía.
            le.customName(display);
            le.setCustomNameVisible(true);
        }
        if (le instanceof Ageable a) a.setAdult();
        keepAlive(le);

        EntityEquipment eq = equip == null || equip.isEmpty() ? null : le.getEquipment();
        if (eq != null) {
            for (Map.Entry<EquipmentSlot, Material> en : equip.entrySet()) {
                if (ThreadLocalRandom.current().nextDouble() <= equipChance) {
                    eq.setItem(en.getKey(), new ItemStack(en.getValue()));
                    eq.setDropChance(en.getKey(), 0f);
                }
            }
        }
        if (le instanceof org.bukkit.entity.Shulker shulker && Dimension.of(loc.getWorld()) == Dimension.END)
            shulker.setColor(boss ? org.bukkit.DyeColor.BLACK : org.bukkit.DyeColor.PURPLE);
        if (target != null && le instanceof Mob m) m.setTarget(target);
        return le;
    }

    /** Un mob del evento no puede desaparecer solo al alejarse los jugadores. Vanilla lo decide con
     *  dos cosas distintas: el flag "PersistenceRequired" (no despawnear por distancia) y el flag de
     *  guardado del chunk (sin él la entidad se pierde cuando la zona se descarga, que es justo lo
     *  que pasaba: la horda se esfumaba al irte lejos). En la API 26.3 lo primero se hace con
     *  {@code Mob#setPersistenceRequired}, pero ese método NO existe en 26.1/26.2, que el plugin
     *  sigue soportando (api-version 26.2), así que se usa su equivalente antiguo, deprecado pero
     *  presente en todas las versiones. {@code Entity#setPersistent} sólo controla el guardado y no
     *  sustituye a esta llamada. Los quita el final del evento, /luna stop y la limpieza de
     *  resume() al arrancar, así que no se acumulan. */
    @SuppressWarnings("deprecation")
    private static void keepAlive(LivingEntity le) {
        le.setRemoveWhenFarAway(false);
        le.setPersistent(true);
    }

    /** Etiquetas de scoreboard de los mobs y jefes de la Luna. */
    public static final String HORDE_TAG = "bloodmoon_horde";
    public static final String BOSS_TAG = "bloodmoon_boss";

    public static boolean isTagged(Entity e) {
        if (e == null) return false;
        return e.getPersistentDataContainer().has(Keys.MOB, PersistentDataType.BYTE)
                || e.getScoreboardTags().contains(HORDE_TAG);
    }

    /**
     * Pasa la marca de la Luna de Sangre a una entidad transformada por vanilla (zombi →
     * ahogado, aldeano → zombi, etc.). Vanilla crea una entidad NUEVA y el PDC se pierde, así
     * que el mob transformado dejaba de contar como mob del evento: ni se contaba en la horda
     * ni lo eliminaba /luna stop ni el final de la Luna de Sangre.
     */
    public static void copyHordeData(LivingEntity from, LivingEntity to) {
        if (from == null || to == null || from.equals(to)) return;
        var src = from.getPersistentDataContainer();
        var dst = to.getPersistentDataContainer();
        Byte mob = src.get(Keys.MOB, PersistentDataType.BYTE);
        if (mob != null) dst.set(Keys.MOB, PersistentDataType.BYTE, mob);
        Double diff = src.get(Keys.DIFF, PersistentDataType.DOUBLE);
        if (diff != null) dst.set(Keys.DIFF, PersistentDataType.DOUBLE, diff);
        Double scale = src.get(Keys.SCALE, PersistentDataType.DOUBLE);
        if (scale != null) dst.set(Keys.SCALE, PersistentDataType.DOUBLE, scale);
        String table = src.get(Keys.TABLE, PersistentDataType.STRING);
        if (table != null) dst.set(Keys.TABLE, PersistentDataType.STRING, table);
        // El mob transformado sigue siendo del mismo jugador: sin esto el cupo se liberaba solo.
        String owner = src.get(Keys.OWNER, PersistentDataType.STRING);
        if (owner != null) dst.set(Keys.OWNER, PersistentDataType.STRING, owner);
        String boss = src.get(Keys.BOSS, PersistentDataType.STRING);
        if (boss != null) dst.set(Keys.BOSS, PersistentDataType.STRING, boss);

        Mutations.copy(from, to);
        to.addScoreboardTag(HORDE_TAG);
        if (from.getScoreboardTags().contains(BOSS_TAG)) to.addScoreboardTag(BOSS_TAG);
        if (from.customName() != null) {
            to.customName(from.customName());
            to.setCustomNameVisible(true);
        }
        keepAlive(to);
        // El ahogado nace con 20 de vida: conserva la vida escalada del mob original.
        AttributeInstance hpFrom = from.getAttribute(Attribute.MAX_HEALTH);
        AttributeInstance hpTo = to.getAttribute(Attribute.MAX_HEALTH);
        if (hpFrom != null && hpTo != null) {
            hpTo.setBaseValue(hpFrom.getBaseValue());
            to.setHealth(Math.max(1, Math.min(hpTo.getValue(), from.getHealth())));
        }
        AttributeInstance spFrom = from.getAttribute(Attribute.MOVEMENT_SPEED);
        AttributeInstance spTo = to.getAttribute(Attribute.MOVEMENT_SPEED);
        if (spFrom != null && spTo != null) spTo.setBaseValue(spFrom.getBaseValue());
    }

    /** Mobs de la horda VIVOS en un mundo (etiquetados y que no son jefes). Lo usa el
     *  placeholder %bloodmoon_horde_count%; lo llama el snapshot cada ~2 s, no PAPI. De paso
     *  resincroniza el cupo por jugador con las entidades reales del mundo. */
    public int countHordeAlive(World w) {
        if (w == null) return 0;
        int n = 0;
        long now = System.currentTimeMillis();
        long expiry = 1000L * Math.max(5, plugin.getConfig().getInt("invasion.orphan-seconds", 45));
        Set<UUID> missing = new HashSet<>();
        Session active = session(w);
        int total = 0;
        Map<UUID, Integer> owned = new HashMap<>();
        for (LivingEntity le : w.getLivingEntities()) {
            if (le.isDead() || !le.isValid() || !isTagged(le)) continue;
            // El jefe no ocupa ni el pozo ni el techo de 40: tiene su cupo propio.
            if (le.getPersistentDataContainer().has(Keys.BOSS, PersistentDataType.STRING)) continue;
            UUID owner = ownerOf(le);
            Player holder = owner == null ? null : Bukkit.getPlayer(owner);
            if (owner != null && active != null && (holder == null || !w.equals(holder.getWorld()))) {
                missing.add(owner);
                if (now - active.absent.computeIfAbsent(owner, k -> now) >= expiry) {
                    le.remove();
                    if (holder == null) aliveByPlayer.remove(owner);
                    continue;
                }
            }
            if (active != null && holder != null) plugin.mutations.pulse(le, holder);
            total++;
            n++;
            if (owner != null) owned.merge(owner, 1, Integer::sum);
        }
        // Los jugadores del mundo se resincronizan con lo que hay de verdad: así un mob muerto,
        // despawnado o transformado no deja el cupo inflado para siempre. El pozo del mundo se
        // reajusta igual (jefes y esbirros incluidos).
        Session s = session(w);
        if (s != null) { s.aliveTotal = total; s.absent.keySet().retainAll(missing); }
        for (Player p : w.getPlayers()) {
            Integer count = owned.get(p.getUniqueId());
            if (count == null) aliveByPlayer.remove(p.getUniqueId());
            else aliveByPlayer.put(p.getUniqueId(), count);
        }
        return n;
    }

    /** Dueño (jugador al que se le asignó) de un mob del evento, o null si no tiene. */
    static UUID ownerOf(Entity e) {
        if (e == null) return null;
        String raw = e.getPersistentDataContainer().get(Keys.OWNER, PersistentDataType.STRING);
        if (raw == null) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Baja de un mob de la horda o de un jefe: devuelve el hueco al pozo y descuenta el cupo
     *  de su dueño. El hueco NO se rellena al instante: lo repone la siguiente oleada, de forma
     *  progresiva. Lo llama EventListener en EntityDeathEvent. */
    public void onHordeMobKilled(LivingEntity mob) {
        // La muerte de un jefe no devuelve hueco: nunca ocupó el pozo ni el cupo de 40.
        if (mob.getPersistentDataContainer().has(Keys.BOSS, PersistentDataType.STRING)) return;
        Session s = session(mob.getWorld());
        if (s != null && s.aliveTotal > 0) s.aliveTotal--;

        UUID owner = ownerOf(mob);
        Player current = owner == null ? null : Bukkit.getPlayer(owner);
        if (current != null && !current.getWorld().equals(mob.getWorld())) return;
        if (owner == null) return;
        int alive = aliveByPlayer.getOrDefault(owner, 0);
        if (alive <= 1) aliveByPlayer.remove(owner);
        else aliveByPlayer.put(owner, alive - 1);
    }

    public int removeTagged(World w) {
        queue.removeIf(batch -> batch.session.world == w);
        int n = 0;
        Set<UUID> owners = new HashSet<>();
        for (LivingEntity le : w.getLivingEntities()) {
            if (!isTagged(le) || plugin.bosses().isBoss(le)) continue;
            UUID owner = ownerOf(le);
            if (owner != null) owners.add(owner);
            le.remove();
            n++;
        }
        // Sin mobs vivos tampoco quedan cupos de esos jugadores ni hueco ocupado en el pozo.
        for (UUID id : owners) {
            Player owner = Bukkit.getPlayer(id);
            if (owner == null || w.equals(owner.getWorld())) aliveByPlayer.remove(id);
        }
        Session s = session(w);
        if (s != null) s.aliveTotal = 0;
        return n;
    }

    public Location findSpawn(Location c, double min, double max) {
        World w = c.getWorld();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        int minY = w.getMinHeight() + 1, maxY = w.getMaxHeight() - 2;
        // 8 intentos en lugar de 12 y las comprobaciones baratas primero: una búsqueda llegaba a
        // pagar 12×17 bloques por CADA mob de la oleada, y por cada bloque tres Block nuevos y
        // tres toString().contains(...).
        for (int i = 0; i < 8; i++) {
            double ang = rnd.nextDouble() * Math.PI * 2;
            double dist = min + rnd.nextDouble() * (max - min);
            int x = c.getBlockX() + (int) Math.round(Math.cos(ang) * dist);
            int z = c.getBlockZ() + (int) Math.round(Math.sin(ang) * dist);
            if (!w.isChunkLoaded(x >> 4, z >> 4)) continue;
            for (int dy : DY) {
                int y = c.getBlockY() + dy;
                if (y <= minY || y >= maxY) continue;
                if (!drySite(w, x, y, z)) continue;
                return new Location(w, x + 0.5, y, z + 0.5);
            }
        }
        return null;
    }
}
