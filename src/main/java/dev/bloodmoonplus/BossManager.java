package dev.bloodmoonplus;

import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.io.File;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Jefes configurables (bosses.yml) con barra de vida, habilidades, tabla de loot y recompensa al mayor daño. */
public final class BossManager {

    record Ability(String type, double cooldown, String[] args) {}

    record BossDef(String id, String name, EntityType type, double health, double damage, double speed, double scale,
                   double knockbackRes, BossBar.Color color, BossBar.Overlay overlay,
                   Map<EquipmentSlot, Material> equipment, List<Ability> abilities, String lootTable,
                   String topTable, boolean announce, int exp,
                   double enrageAt, double enrageCooldown, double enrageDamage,
                   boolean powered) {}


    record Spawn(String boss, int delay, double chance, double minDifficulty, int count, boolean scaleCount) {}

    /** Etiqueta de los mini-jefes que invoca un jefe (creepers que sí mueren al explotar).
     *  Su explosión nunca rompe bloques, ni siquiera fuera de un evento. */
    static final String MINION_TAG = "bloodmoon_minion";

    /** Tope de mini-jefes vivos por jefe (rendimiento y dificultad contenida). */
    private static final int MAX_MINIONS = 6;
    /** Tope de bloques que una detonación puede destruir. */
    private static final int MAX_BLAST_BLOCKS = 1400;

    public record Pending(String bossId, long atMs) {}

    static final class Instance {
        final UUID id;
        final BossDef def;
        final BossBar bar;
        final double diff;
        final World world;
        /** De dónde salió el jefe: MYTHICMOBS o VANILLA. Lo usan los placeholders
         *  (%bloodmoon_boss_type%); antes se informaba VANILLA incluso para los de Mythic. */
        final String source;
        final Map<UUID, Double> damage = new HashMap<>();
        final long[] nextUse;
        /** Segunda fase: se activa una sola vez al bajar de enrage-at de vida. */
        boolean enraged = false;
        boolean unloaded;

        Instance(UUID id, BossDef def, double diff, World world, boolean fromMythic) {
            this.id = id;
            this.def = def;
            this.diff = diff;
            this.world = world;
            this.source = fromMythic ? "MYTHICMOBS" : "VANILLA";
            this.bar = BossBar.bossBar(Util.mini(def.name()), 1f, def.color(), def.overlay());
            this.nextUse = new long[def.abilities().size()];
            long now = System.currentTimeMillis();
            for (int i = 0; i < nextUse.length; i++) {
                nextUse[i] = now + (long) (def.abilities().get(i).cooldown() * 1000);
            }
        }
    }

    private final BloodMoonPlus plugin;
    private final Map<String, Dimension> origins = new HashMap<>();
    boolean belongs(String id, World world) { return origins.get(id) == Dimension.of(world); }
    Dimension origin(String id) { return origins.get(id); }

    private final Map<String, BossDef> defs = new LinkedHashMap<>();
    private final List<Spawn> spawns = new ArrayList<>();
    private final Map<UUID, Instance> alive = new HashMap<>();
    /** Avisos de habilidades que fallaron, ya emitidos (clave idJefe/tipoHabilidad). */
    private final Set<String> abilityWarnings = new HashSet<>();

    /**
     * Verdadero mientras el plugin está invocando a un jefe de la Luna.
     * Sirve para que el guardián anti-Wither permita el spawn del jefe
     * (que aún no lleva la etiqueta en el instante del CreatureSpawnEvent).
     */
    private static volatile boolean spawningBoss = false;

    static boolean isSpawningBoss() { return spawningBoss; }

    BossManager(BloodMoonPlus plugin) { this.plugin = plugin; }

    void reload() {
        defs.clear();
        spawns.clear();
        abilityWarnings.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "bosses.yml"));
        origins.clear();
        readProfile(y, Dimension.SURFACE);
        for (Dimension d : Dimension.values()) {
            if (d != Dimension.SURFACE && plugin.profile(d) != null) readProfile(plugin.profile(d), d);
        }
        plugin.getLogger().info("Jefes cargados: " + defs.size());
    }

    private void readProfile(ConfigurationSection y, Dimension dimension) {
        ConfigurationSection bs = y.getConfigurationSection("bosses");
        if (bs != null) {
            for (String id : bs.getKeys(false)) {
                ConfigurationSection s = bs.getConfigurationSection(id);
                if (s == null) continue;
                if (defs.containsKey(id)) {
                    plugin.getLogger().warning("ID de jefe duplicado: " + id);
                    continue;
                }
                // Cada campo se valida por separado: un color o un overlay mal escrito NO debe
                // borrar el jefe entero (antes un 'bar-color: BLACK' inexistente en Adventure
                // hacía que el jefe desapareciera con solo un warning críptico).
                EntityType type;
                BossBar.Color color;
                BossBar.Overlay overlay;
                try {
                    type = EntityType.valueOf(s.getString("type", "ZOMBIE").trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("bosses.yml: 'type' inválido en '" + id + "' ('"
                            + s.getString("type") + "'); se usa ZOMBIE.");
                    type = EntityType.ZOMBIE;
                }
                try {
                    color = BossBar.Color.valueOf(s.getString("bar-color", "RED").trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("bosses.yml: 'bar-color' inválido en '" + id + "' ('"
                            + s.getString("bar-color") + "'); debe ser PINK/BLUE/RED/GREEN/YELLOW/PURPLE/WHITE. Se usa RED.");
                    color = BossBar.Color.RED;
                }
                try {
                    overlay = BossBar.Overlay.valueOf(s.getString("bar-overlay", "NOTCHED_10").trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("bosses.yml: 'bar-overlay' inválido en '" + id + "' ('"
                            + s.getString("bar-overlay") + "'); se usa NOTCHED_10.");
                    overlay = BossBar.Overlay.NOTCHED_10;
                }
                List<Ability> abilities = new ArrayList<>();
                for (String a : s.getStringList("abilities")) {
                    String[] p = a.split(":");
                    if (p.length < 2) continue;
                    try {
                        abilities.add(new Ability(p[0].trim().toUpperCase(Locale.ROOT), Double.parseDouble(p[1].trim()),
                                Arrays.copyOfRange(p, 2, p.length)));
                    } catch (NumberFormatException ex) {
                        plugin.getLogger().warning("bosses.yml: habilidad inválida '" + a + "' en " + id);
                    }
                }
                if (!dimension.accepts(type)) {
                    plugin.getLogger().warning("Tipo incompatible en " + dimension.title + ": " + id);
                    continue;
                }
                origins.put(id, dimension);
                ConfigurationSection eqSec = s.getConfigurationSection("equipment");
                defs.put(id, new BossDef(id, s.getString("name", id), type, s.getDouble("health", 200),
                        s.getDouble("damage", 1), s.getDouble("speed", 1), s.getDouble("scale", 0),
                        s.getDouble("knockback-resistance", 0), color, overlay,
                        EventManager.parseEquipment(eqSec == null ? null : eqSec.getValues(false)),
                        abilities, plugin.rewards.boss(dimension,id,false,s.getString("loot-table")),
                        plugin.rewards.boss(dimension,id,true,s.getString("top-damage-table")),
                        s.getBoolean("announce", true), s.getInt("exp", 0),
                        s.getDouble("enrage-at", 0), s.getDouble("enrage-cooldown", 0.6),
                        s.getDouble("enrage-damage", 1.5), s.getBoolean("powered", false)));
            }
        }
        for (Map<?, ?> m : y.getMapList("spawns")) {
            if (origins.get(Util.str(m,"boss","")) != dimension) continue;
            Object sc = m.get("scale-count");
            spawns.add(new Spawn(Util.str(m, "boss", ""), (int) Util.num(m, "delay-seconds", 60),
                    Util.num(m, "chance", 1), Util.num(m, "min-difficulty", 1), (int) Util.num(m, "count", 1),
                    sc != null && Boolean.parseBoolean(sc.toString())));
        }
    }

    BossDef definition(String id) { return defs.get(id); }
    public Set<String> ids() { return defs.keySet(); }

    public boolean isBoss(Entity e) { return alive.containsKey(e.getUniqueId()); }
    void track(Instance boss) { alive.put(boss.id, boss); }

    // Los UUID y el registro de daño sobreviven a una descarga de entidades.
    void suspend(UUID id) {
        Instance bi = alive.get(id);
        if (bi != null) {
            bi.unloaded = true;
            hideBar(bi);
        }
    }

    void loaded(Entity entity) {
        Instance bi = alive.get(entity.getUniqueId());
        if (bi != null) {
            bi.unloaded = false;
        } else if (entity.getPersistentDataContainer().has(Keys.BOSS, PersistentDataType.STRING)) {
            // Terminó la Luna o /luna killmobs retiró el jefe mientras su zona estaba descargada.
            entity.remove();
        }
    }

    public boolean suspended(UUID id) {
        Instance bi = alive.get(id);
        return bi != null && bi.unloaded;
    }

    // ------------------------------------------------------------------ programación

    void plan(EventManager.Session s, boolean resumed) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (Spawn sp : spawns) {
            if (!belongs(sp.boss(), s.world) || s.difficulty < sp.minDifficulty()) continue;
            if (rnd.nextDouble() > sp.chance()) continue;
            int n = sp.count();
            if (sp.scaleCount()) n = Math.max(1, (int) Math.round(n * Math.sqrt(s.difficulty)));
            long at = s.startMs + sp.delay() * 1000L;
            if (resumed && at < System.currentTimeMillis()) continue;
            for (int i = 0; i < n; i++) s.pendingBosses.add(new Pending(sp.boss(), at + i * 2000L));
        }
    }

    /** Un jefe no aparece al vencer su horario: queda en la cola de la sesión y sale al inicio de
     *  la siguiente oleada, que reserva su hueco en el pozo. Así jefes y esbirros se reparten en
     *  las oleadas en lugar de caer a mitad de tick. */
    void tickSpawns(EventManager.Session s, long now) {
        if (s.pendingBosses.isEmpty()) return;
        Iterator<Pending> it = s.pendingBosses.iterator();
        while (it.hasNext()) {
            Pending p = it.next();
            if (now < p.atMs()) continue;
            it.remove();
            s.dueBosses.add(p.bossId());
        }
    }

    /** Invoca el jefe sobre un jugador elegible al azar del mundo del evento. */
    public boolean spawn(EventManager.Session s, String bossId) {
        BossDef d = defs.get(bossId);
        if (d == null || !belongs(bossId, s.world) || "NONE".equals(plugin.worldConfigs().get(s.world.getName()).boss().mode())) return false;
        List<Player> candidates = new ArrayList<>();
        for (Player p : s.world.getPlayers()) if (plugin.events().eligible(p, s)) candidates.add(p);
        Collections.shuffle(candidates);
        for (Player p : candidates) {
            Location site = plugin.events().nearPlayer(p, d.type());
            if (site != null) return spawnAtSite(s.world, s.difficulty, d, p, site);
        }
        return false;
    }

    /** /luna boss <id> <jugador>: invoca el jefe junto a ESE jugador concreto. */
    public boolean spawnAt(EventManager.Session s, String bossId, Player target) {
        BossDef d = defs.get(bossId);
        if (d == null || target == null || !target.isOnline() || target.isDead()) return false;
        if (!target.getWorld().equals(s.world)) return false;
        return spawn(s, d, target);
    }

    /** Invocación manual con un evento activo: usa la dificultad de la sesión. */
    private boolean spawn(EventManager.Session s, BossDef d, Player target) {
        return spawn(s.world, s.difficulty, d, target);
    }

    /** Invocación manual SIN evento, junto al jugador indicado (mundo y dificultad 1.0). */
    public boolean spawnNear(String bossId, Player target) {
        BossDef d = defs.get(bossId);
        if (d == null || target == null || !target.isOnline() || target.isDead()) return false;
        return spawn(target.getWorld(), 1.0, d, target);
    }

    /** Invocación manual SIN evento, en el spawn del mundo indicado. */
    public boolean spawnInWorld(String bossId, World world) {
        BossDef d = defs.get(bossId);
        if (d == null || world == null) return false;
        return spawn(world, 1.0, d, null);
    }

    /** Cuerpo de la invocación. 'target' puede ser null (jefe en el spawn del mundo). */
    private boolean spawn(World world, double difficulty, BossDef d, Player target) {
        if (!belongs(d.id(), world)) return false;
        Location loc = target == null ? plugin.events().findSpawn(world.getSpawnLocation(), 3, 4)
                : plugin.events().nearPlayer(target, d.type());
        if (loc == null || !EventManager.fits(loc, d.type())) return false;
        return spawnAtSite(world, difficulty, d, target, loc);
    }

    private boolean spawnAtSite(World world, double difficulty, BossDef d, Player target, Location loc) {
        var bossCfg = plugin.worldConfigs().get(world.getName()).boss();
        LivingEntity le = null;
        // El jefe de Mythic no pasa por EventManager.spawn, así que su hueco hay que sumarlo aquí.
        boolean mythicSpawned = false;

        boolean mythicWanted = Dimension.of(world) == Dimension.SURFACE && "MYTHICMOBS".equals(bossCfg.mode()) && bossCfg.mythicEnabled();
        // El mundo pide Mythic pero el plugin no está (o es incompatible): antes se caía
        // silenciosamente al jefe vanilla sin explicar por qué.
        if (mythicWanted && !plugin.mythic().isAvailable()) {
            if (plugin.messages().announce("bosses", true))
                plugin.messages().world(world, "boss.mythic-unavailable", "world", world.getName());
            // FallbackToVanilla: false significa "sin MythicMobs no hay jefe". Antes la opción se
            // ignoraba cuando el plugin no estaba instalado y el jefe vanilla salía igual.
            if (!bossCfg.mythicFallback()) return false;
        }

        // Modo MYTHICMOBS: delega a Mythic si está disponible
        if (mythicWanted && plugin.mythic().isAvailable()) {
            String mythicName = bossCfg.mythicInternalName();
            if (plugin.mythic().mobExists(mythicName)) {
                spawningBoss = true;
                try {
                    le = plugin.mythic().spawn(mythicName, loc, difficulty);
                } finally {
                    spawningBoss = false;
                }
                if (le != null) {
                    mythicSpawned = true;
                    String display = plugin.mythic().getDisplayName(mythicName);
                    le.customName(Util.mini(display));
                    world.strikeLightningEffect(loc);
                    if (plugin.messages().announce("bosses", true))
                        plugin.messages().world(world, "boss.spawn", "boss", display);
                    for (Player p : world.getPlayers()) p.playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 1f, 0.7f);
                    plugin.stats().recordBossSpawned();
                }
            } else {
                if (plugin.messages().announce("bosses", true))
                    plugin.messages().world(world, "boss.mythic-not-found", "name", mythicName, "world", world.getName());
            }
            // Si Mythic falla y hay fallback, crear vanilla
            if (le == null && bossCfg.mythicFallback()) {
                if (plugin.messages().announce("bosses", true))
                    plugin.messages().world(world, "boss.mythic-fallback", "world", world.getName());
            } else if (le == null) {
                return false;
            }
        }

        // Modo NONE: no crear nada
        if ("NONE".equals(bossCfg.mode()) && le == null) {
            if (plugin.messages().announce("bosses", true)) plugin.messages().world(world, "boss.disabled");
            return false;
        }

        // Vanilla fallback o modo VANILLA
        if (le == null) {
            spawningBoss = true;
            try {
                le = plugin.events().spawnBoss(loc, d.type(), d.health(), d.damage(), d.speed(), d.name(),
                        d.equipment(), 1.0, difficulty, null, target);
            } finally {
                spawningBoss = false;
            }
            if (le == null) return false;
            le.getPersistentDataContainer().set(Keys.BOSS, PersistentDataType.STRING, d.id());
            le.setCustomNameVisible(true);
            if (d.scale() > 0) {
                AttributeInstance sc = le.getAttribute(Attribute.SCALE);
                if (sc != null) sc.setBaseValue(d.scale());
            }
            if (d.knockbackRes() > 0) {
                AttributeInstance kb = le.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
                if (kb != null) kb.setBaseValue(Math.min(1.0, d.knockbackRes()));
            }
            // Jefes creeper: 'powered: true' los marca como cargados (aspecto eléctrico). Su
            // explosión se cancela en EventListener, así que no mueren ni rompen el terreno.
            if (le instanceof org.bukkit.entity.Creeper c) {
                if (d.powered()) c.setPowered(true);
                c.setExplosionRadius(0);
            }
            // El contador sube SIEMPRE: antes vivía dentro del if de announce y un jefe con
            // 'announce: false' no se contaba en %bloodmoon_total_bosses_spawned%.
            plugin.stats().recordBossSpawned();
            if (d.announce() && plugin.messages().announce("bosses", true)) {
                world.strikeLightningEffect(loc);
                plugin.messages().world(world, "boss.spawn", "boss", d.name());
                for (Player p : world.getPlayers()) p.playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 1f, 0.7f);
            }
        } else {
            // Marcar también los Mythic como boss para que la BossBar y recompensas funcionen
            le.getPersistentDataContainer().set(Keys.BOSS, PersistentDataType.STRING, d.id());
            le.setCustomNameVisible(true);
        }

        // Etiqueta para que el datapack anti-Wither exima a los jefes de la Luna de Sangre.
        le.addScoreboardTag(EventManager.BOSS_TAG);
        le.addScoreboardTag(EventManager.HORDE_TAG);
        // El jefe no ocupa el pozo ni el techo de 40 (tiene su cupo propio y prioritario), así que
        // no suma nada aquí: solo sus esbirros, que nacen por spawnMinion.
        track(new Instance(le.getUniqueId(), d, difficulty, world, mythicSpawned));
        return true;
    }

    // ------------------------------------------------------------------ tick de habilidades y barras

    void tick() {
        long now = System.currentTimeMillis();
        for (Iterator<Instance> it = alive.values().iterator(); it.hasNext(); ) {
            Instance bi = it.next();
            if (bi.unloaded) continue;
            Entity ent = Bukkit.getEntity(bi.id);
            if (!(ent instanceof LivingEntity le) || le.isDead() || !le.isValid()) {
                hideBar(bi);
                it.remove();
                continue;
            }
            double frac = Math.max(0, Math.min(1, le.getHealth() / Util.maxHealth(le)));
            bi.bar.progress((float) frac);
            // Solo se envía el paquete cuando el estado cambia: esto corre cada 0.5 s por jefe
            // y antes reenviaba la barra a TODOS los jugadores online en cada pasada.
            for (Player p : Bukkit.getOnlinePlayers()) {
                boolean sameWorld = p.getWorld().equals(le.getWorld());
                boolean shown = EventManager.barShows(bi.bar, p);
                if (sameWorld && !shown) p.showBossBar(bi.bar);
                else if (!sameWorld && shown) p.hideBossBar(bi.bar);
            }
            // Segunda fase (enloquecida): al bajar del umbral, se activa una sola vez
            if (!bi.enraged && bi.def.enrageAt() > 0 && frac <= bi.def.enrageAt()) {
                enrage(bi, le);
            }
            // Una sola búsqueda de jugadores por jefe y tick: antes cada habilidad pedida
            // recorría y asignaba su propia lista (5 listas por jefe cada 10 ticks).
            List<Player> near = null;
            for (int i = 0; i < bi.def.abilities().size(); i++) {
                if (now < bi.nextUse[i]) continue;
                if (near == null) near = nearbyPlayers(le, 40);
                Ability a = bi.def.abilities().get(i);
                boolean used;
                try {
                    used = use(bi, le, a, near);
                } catch (Exception ex) {
                    // Una habilidad que falla no puede cortar el tick del resto del kit ni
                    // reintentarse dos veces por segundo: se avisa una vez por jefe y tipo
                    // y se reinicia su recarga como si se hubiera usado.
                    String key = bi.def.id() + "/" + a.type();
                    if (abilityWarnings.add(key)) {
                        plugin.getLogger().warning("La habilidad " + a.type() + " de '" + bi.def.id()
                                + "' falló y se omite: " + ex);
                    }
                    used = true;
                }
                if (used) {
                    double cd = a.cooldown() * (bi.enraged ? bi.def.enrageCooldown() : 1.0);
                    bi.nextUse[i] = now + (long) (cd * 1000);
                }
            }
        }
    }

    /** Activa la segunda fase: más rápido, más fuerte y con las habilidades recargadas. */
    private void enrage(Instance bi, LivingEntity boss) {
        bi.enraged = true;
        World w = boss.getWorld();
        int dur = 20 * 60 * 60; // 60 min (cubre de sobra el resto del evento)
        boss.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, dur, 1));
        boss.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, dur, 1));
        Location loc = boss.getLocation().add(0, 1, 0);
        w.playSound(loc, Sound.ENTITY_ENDER_DRAGON_GROWL, 2f, 0.4f);
        w.playSound(loc, Sound.ENTITY_WITHER_SPAWN, 1.5f, 0.5f);
        if (plugin.events().particles()) w.spawnParticle(Particle.SOUL_FIRE_FLAME, loc, 120, 1.4, 1.4, 1.4, 0.05);
        if (plugin.events().particles()) w.spawnParticle(Particle.FLAME, loc, 120, 1.4, 1.4, 1.4, 0.08);
        if (plugin.events().particles()) w.spawnParticle(Particle.DUST, loc, 90, 1.4, 1.4, 1.4, 0.05,
                new Particle.DustOptions(org.bukkit.Color.fromRGB(255, 0, 0), 2.2f));
        // Recarga inmediata de todas las habilidades
        long now = System.currentTimeMillis();
        for (int i = 0; i < bi.nextUse.length; i++) bi.nextUse[i] = now;
        for (Player p : w.getPlayers()) {
            p.playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 1f, 0.5f);
            p.sendMessage(plugin.messages().prefixed("boss.enraged", "boss", bi.def.name()));
        }
    }

    private List<Player> nearbyPlayers(LivingEntity boss, double radius) {
        List<Player> out = new ArrayList<>();
        for (Player p : boss.getWorld().getPlayers()) {
            if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) continue;
            if (p.isDead()) continue;
            if (p.getLocation().distanceSquared(boss.getLocation()) <= radius * radius) out.add(p);
        }
        return out;
    }

    private int minionsAlive(LivingEntity boss) {
        int n = 0;
        for (Entity e : boss.getWorld().getNearbyEntities(boss.getLocation(), 64, 48, 64)) {
            if (e.getScoreboardTags().contains(MINION_TAG)) n++;
        }
        return n;
    }

    /** Fase enloquecida: abre un cráter esférico. Barrido acotado y con tope de bloques, una
     *  sola vez por detonación, para que romper terreno no cueste más que la propia pelea. */
    private int blastTerrain(World w, Location center, int radius) {
        int broken = 0;
        int r2 = radius * radius;
        for (int x = -radius; x <= radius && broken < MAX_BLAST_BLOCKS; x++) {
            for (int y = -radius; y <= radius && broken < MAX_BLAST_BLOCKS; y++) {
                for (int z = -radius; z <= radius && broken < MAX_BLAST_BLOCKS; z++) {
                    if (x * x + y * y + z * z > r2) continue;
                    org.bukkit.block.Block b = w.getBlockAt(center.getBlockX() + x, center.getBlockY() + y,
                            center.getBlockZ() + z);
                    if (b.isEmpty() || b.isLiquid()) continue;
                    if (b.getType().getHardness() < 0) continue; // bedrock, barrera, portal...
                    b.setType(Material.AIR, false);
                    broken++;
                }
            }
        }
        return broken;
    }

    /** Mini-jefe creeper: mediano, cargado y con la mecha encendida. Explota y muere en la
     *  explosión; su daño no toca al jefe que lo invocó (el jefe es inmune a explosiones). */
    private boolean spawnMini(Location loc, int fuseSec, double power, Player victim) {
        World w = loc.getWorld();
        if (w == null) return false;
        // El pozo manda también aquí: con el presupuesto lleno no nace otra cría.
        if (!plugin.events().room(victim) || !EventManager.fits(loc, EntityType.CREEPER)) return false;
        org.bukkit.entity.Creeper c = w.spawn(loc, org.bukkit.entity.Creeper.class);
        if (!c.isValid()) return false;
        c.customName(Util.mini("<green><bold>Cría del Cataclismo"));
        c.setCustomNameVisible(true);
        AttributeInstance hp = c.getAttribute(Attribute.MAX_HEALTH);
        if (hp != null) { hp.setBaseValue(30); c.setHealth(30); }
        AttributeInstance sc = c.getAttribute(Attribute.SCALE);
        if (sc != null) sc.setBaseValue(1.3);
        c.setPowered(true);
        c.setExplosionRadius((int) Math.max(1, Math.round(power)));
        // La mecha de Paper se mide por HINCHAZÓN: el creeper detona cuando su swell llega a
        // maxFuseTicks, no cuando baja a cero. Arrancarla en maxFuseTicks la dejaba ya
        // detonada y la cría reventaba en el tick siguiente en vez de aguantar sus 3 s (y
        // Paper lanza "IllegalArgumentException: ticks > maxFuseTicks" si se pasa). Se
        // amplía el máximo y la hinchazón arranca en 0: la mecha dura fuseSec segundos.
        int wantedFuse = Math.max(20, fuseSec * 20);
        c.setMaxFuseTicks(wantedFuse);
        c.setFuseTicks(0);
        c.setIgnited(true);
        c.addScoreboardTag(EventManager.HORDE_TAG);
        c.addScoreboardTag(MINION_TAG);
        // Ocupa su hueco al nacer, sin esperar al resync de countHordeAlive.
        plugin.events().countInPool(c, victim);
        return true;
    }

    private static double arg(Ability a, int i, double def) {
        if (i >= a.args().length) return def;
        try { return Double.parseDouble(a.args()[i].trim()); } catch (NumberFormatException e) { return def; }
    }

    private boolean use(Instance bi, LivingEntity boss, Ability a, List<Player> near) {
        if (near.isEmpty()) return false;
        World w = boss.getWorld();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        // Multiplicador de daño de la segunda fase (enloquecido)
        double em = bi.enraged ? bi.def.enrageDamage() : 1.0;
        switch (a.type()) {
            case "SUMMON" -> {
                int count = (int) arg(a, 0, 3);
                EntityType type;
                try {
                    type = EntityType.valueOf((a.args().length > 1 ? a.args()[1] : "ZOMBIE").trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) { return false; }
                int n = Math.max(1, (int) Math.round(count * plugin.scaled(bi.diff, "horde-size")));
                for (int i = 0; i < n; i++) {
                    Player victim = near.get(rnd.nextInt(near.size()));
                    Location loc = plugin.events().nearPlayer(victim, type);
                    if (loc != null) plugin.events().spawnMinion(loc, type, bi.diff, victim);
                }
                w.playSound(boss.getLocation(), Sound.ENTITY_EVOKER_PREPARE_SUMMON, 1.5f, 0.8f);
                if (plugin.events().particles()) w.spawnParticle(Particle.SOUL, boss.getLocation().add(0, 1, 0), 40, 1, 1, 1, 0.05);
                return true;
            }
            case "SLAM" -> {
                double radius = arg(a, 0, 7);
                double dmg = arg(a, 1, 6);
                List<Player> hit = nearbyPlayers(boss, radius);
                if (hit.isEmpty()) return false;
                for (Player p : hit) {
                    p.damage(dmg * em, boss);
                    Vector dir = p.getLocation().toVector().subtract(boss.getLocation().toVector()).setY(0);
                    if (dir.lengthSquared() < 0.01) dir = new Vector(rnd.nextDouble() - 0.5, 0, rnd.nextDouble() - 0.5);
                    p.setVelocity(dir.normalize().multiply(1.1).setY(0.55));
                }
                w.playSound(boss.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 0.7f);
                if (plugin.events().particles()) w.spawnParticle(Particle.CLOUD, boss.getLocation(), 70, radius / 2, 0.3, radius / 2, 0.08);
                return true;
            }
            case "LIGHTNING" -> {
                int count = (int) arg(a, 0, 3);
                double dmg = arg(a, 1, 8);
                Collections.shuffle(near);
                for (int i = 0; i < Math.min(count, near.size()); i++) {
                    Player p = near.get(i);
                    w.strikeLightningEffect(p.getLocation());
                    p.damage(dmg * em, boss);
                }
                return true;
            }
            case "AURA" -> {
                double radius = arg(a, 0, 12);
                String eff = a.args().length > 1 ? a.args()[1] : "wither";
                int secs = (int) arg(a, 2, 6);
                int amp = (int) arg(a, 3, 0);
                PotionEffectType type = Reg.effect(eff);
                if (type == null) return false;
                List<Player> hit = nearbyPlayers(boss, radius);
                if (hit.isEmpty()) return false;
                for (Player p : hit) p.addPotionEffect(new PotionEffect(type, secs * 20, amp));
                if (plugin.events().particles()) w.spawnParticle(Particle.SOUL_FIRE_FLAME, boss.getLocation().add(0, 1, 0), 60, radius / 3, 1, radius / 3, 0.02);
                return true;
            }
            // ------------------------------------------------------- habilidades avanzadas (Plus 2.0)
            case "SONIC_BOOM" -> {
                // Onda expansiva del Warden: daña y lanza lejos a los jugadores cercanos
                double radius = arg(a, 0, 10);
                double dmg = arg(a, 1, 10);
                List<Player> hit = nearbyPlayers(boss, radius);
                if (hit.isEmpty()) return false;
                for (Player p : hit) {
                    p.damage(dmg * em, boss);
                    Vector dir = p.getLocation().toVector().subtract(boss.getLocation().toVector()).setY(0);
                    if (dir.lengthSquared() < 0.01) dir = new Vector(rnd.nextDouble() - 0.5, 0, rnd.nextDouble() - 0.5);
                    p.setVelocity(dir.normalize().multiply(1.8).setY(0.7));
                }
                w.playSound(boss.getLocation(), Sound.ENTITY_WARDEN_SONIC_BOOM, 2f, 1f);
                if (plugin.events().particles()) w.spawnParticle(Particle.SONIC_BOOM, boss.getLocation().add(0, 1, 0), 1);
                if (plugin.events().particles()) w.spawnParticle(Particle.SCULK_SOUL, boss.getLocation().add(0, 1, 0), 40, radius / 3, 1, radius / 3, 0.02);
                return true;
            }
            case "PULL" -> {
                // Atrae a los jugadores hacia el jefe (gravedad de sangre)
                double radius = arg(a, 0, 14);
                double power = arg(a, 1, 1.2);
                List<Player> hit = nearbyPlayers(boss, radius);
                if (hit.isEmpty()) return false;
                for (Player p : hit) {
                    Vector dir = boss.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
                    if (dir.lengthSquared() < 0.01) continue;
                    p.setVelocity(dir.normalize().multiply(power).setY(0.35));
                }
                w.playSound(boss.getLocation(), Sound.ENTITY_WARDEN_SONIC_CHARGE, 1.5f, 0.7f);
                if (plugin.events().particles()) w.spawnParticle(Particle.SQUID_INK, boss.getLocation().add(0, 1, 0), 50, radius / 3, 1, radius / 3, 0.05);
                return true;
            }
            case "VORTEX" -> {
                // ABSORCIÓN: el jefe arrastra a los jugadores hacia él durante varios segundos y
                // los daña al llegar a su cuerpo (el creeper cargado "absorbe" a su presa).
                // Args: radio : segundos : fuerza : daño
                double radius = arg(a, 0, 14);
                int seconds = Math.max(1, (int) arg(a, 1, 4));
                double force = arg(a, 2, 1.4);
                double dmg = arg(a, 3, 2);
                List<Player> hit = nearbyPlayers(boss, radius);
                if (hit.isEmpty()) return false;
                w.playSound(boss.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 1.4f, 0.5f);
                final LivingEntity vb = boss;
                final double vradius = radius, vforce = force, vdmg = dmg * em;
                new org.bukkit.scheduler.BukkitRunnable() {
                    // Se ejecuta cada 2 ticks: 10 pasos por segundo (antes duraba el doble).
                    int ticks = seconds * 10;

                    @Override
                    public void run() {
                        if (ticks-- <= 0 || vb.isDead() || !vb.isValid()) { cancel(); return; }
                        World vw = vb.getWorld();
                        Location bl = vb.getLocation();
                        if (plugin.events().particles()) vw.spawnParticle(Particle.PORTAL, bl.clone().add(0, 1.2, 0), 30, 1.2, 1.2, 1.2, 0.3);
                        for (Player p : vw.getPlayers()) {
                            if (p.isDead() || p.getGameMode() == GameMode.SPECTATOR) continue;
                            if (!p.getWorld().equals(vw)) continue;
                            double dist = p.getLocation().distance(bl);
                            if (dist > vradius) continue;
                            Vector pull = bl.toVector().subtract(p.getLocation().toVector());
                            if (pull.lengthSquared() < 0.01) continue;
                            p.setVelocity(pull.normalize().multiply(vforce).setY(0.15));
                            if (dist <= 2.5) p.damage(vdmg, vb);
                        }
                    }
                }.runTaskTimer(plugin, 0L, 2L);
                return true;
            }
            case "SKULL" -> {
                // Dispara calaveras de wither a los jugadores. El jefe SÍ rompe bloques (yield 1),
                // igual que el Wither vanilla: la protección de terreno exime al jefe.
                int count = (int) arg(a, 0, 3);
                Collections.shuffle(near);
                int fired = 0;
                for (int i = 0; i < Math.min(count, near.size()); i++) {
                    Player p = near.get(i);
                    Vector dir = p.getLocation().add(0, 1, 0).toVector()
                            .subtract(boss.getLocation().add(0, 1.5, 0).toVector());
                    if (dir.lengthSquared() < 0.01) continue;
                    org.bukkit.entity.WitherSkull ws = w.spawn(boss.getLocation().add(0, 1.5, 0),
                            org.bukkit.entity.WitherSkull.class);
                    ws.setShooter(boss);
                    ws.setDirection(dir.normalize().multiply(1.2));
                    ws.setCharged(true);
                    // El jefe SÍ puede romper bloques con sus calaveras (comportamiento vanilla).
                    // El listener de explosiones protege el terreno de los mobs de la horda,
                    // pero deja pasar al jefe.
                    ws.setYield(1f);
                    fired++;
                }
                w.playSound(boss.getLocation(), Sound.ENTITY_WITHER_SHOOT, 1.5f, 0.8f);
                return fired > 0;
            }
            case "CHARGE" -> {
                // Embestida del Devastador: se lanza hacia un jugador y arrolla durante ~2 s
                // (20 pasos cada 2 ticks); la velocidad lo aleja rápido del mismo punto.
                double power = arg(a, 0, 1.4);
                double dmg = arg(a, 1, 9);
                Player tp = near.get(rnd.nextInt(near.size()));
                Vector dir = tp.getLocation().toVector().subtract(boss.getLocation().toVector()).setY(0);
                if (dir.lengthSquared() < 0.01) return false;
                dir.normalize();
                boss.setVelocity(dir.clone().multiply(power).setY(0.2));
                w.playSound(boss.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 1.6f, 0.6f);
                final LivingEntity fb = boss;
                final double fdmg = dmg;
                final int[] ticks = {20};
                Bukkit.getScheduler().runTaskTimer(plugin, task -> {
                    if (ticks[0]-- <= 0 || fb.isDead() || !fb.isValid()) { task.cancel(); return; }
                    for (Player p : fb.getWorld().getPlayers()) {
                        if (p.isDead()) continue;
                        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) continue;
                        if (p.getLocation().distanceSquared(fb.getLocation()) <= 9) {
                            p.damage(fdmg * em, fb);
                            Vector away = p.getLocation().toVector().subtract(fb.getLocation().toVector()).setY(0);
                            if (away.lengthSquared() > 0.01) p.setVelocity(away.normalize().multiply(1.2).setY(0.5));
                        }
                    }
                    if (plugin.events().particles()) fb.getWorld().spawnParticle(Particle.CLOUD, fb.getLocation(), 10, 0.4, 0.2, 0.4, 0.05);
                }, 0L, 2L);
                return true;
            }
            case "EXPLODE" -> {
                // La explosión que caracteriza al creeper: área grande (15 por defecto) y daño con
                // caída por distancia. NO rompe bloques y NO puede matar al propio jefe (es inmune
                // a las explosiones en EventListener), así que puede detonar sin autodestruirse.
                // Args: radio : daño
                double radius = arg(a, 0, 15);
                double dmg = arg(a, 1, 12);
                Location loc = boss.getLocation().clone().add(0, 0.6, 0);
                boolean anyone = false;
                for (Player p : near) {
                    if (p.getLocation().distanceSquared(loc) <= radius * radius) { anyone = true; break; }
                }
                if (!anyone) return false;
                w.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 3f, 0.5f);
                w.playSound(loc, Sound.ENTITY_DRAGON_FIREBALL_EXPLODE, 2f, 0.6f);
                // Partículas contenidas: una detonación no debe costar cientos de paquetes.
                if (plugin.events().particles()) w.spawnParticle(Particle.EXPLOSION_EMITTER, loc, 1);
                if (plugin.events().particles()) w.spawnParticle(Particle.FLAME, loc, 60, radius / 2.5, 0.6, radius / 2.5, 0.06);
                if (plugin.events().particles()) w.spawnParticle(Particle.SMOKE, loc, 35, radius / 3, 0.5, radius / 3, 0.04);
                // Fase enloquecida: la explosión revienta el terreno (cráter de ~6 bloques).
                // En fase normal solo empuja, para no destruir el mapa cada 50 s.
                if (bi.enraged && !plugin.events().protectTerrain()) blastTerrain(w, loc, 6);
                int processed = 0;
                for (Entity ent : w.getNearbyEntities(loc, radius, radius, radius)) {
                    // Tope duro: una granja con cientos de mobs apilados no puede colgar el tick.
                    if (processed >= 48) break;
                    if (ent.equals(boss) || !(ent instanceof LivingEntity le)) continue;
                    if (le.isDead()) continue;
                    if (le instanceof Player p && (p.isDead() || p.getGameMode() == GameMode.SPECTATOR)) continue;
                    if (le.getPersistentDataContainer().has(Keys.BOSS, PersistentDataType.STRING)) continue;
                    processed++;
                    double dist = le.getLocation().distance(loc);
                    // 100 % en el centro, 25 % en el borde del radio
                    double falloff = Math.max(0.25, 1 - dist / radius);
                    le.damage(dmg * em * falloff, boss);
                    Vector away = le.getLocation().toVector().subtract(loc.toVector()).setY(0);
                    if (away.lengthSquared() > 0.01) le.setVelocity(away.normalize().multiply(1.4).setY(0.6));
                    else le.setVelocity(new Vector(0, 0.8, 0));
                }
                return true;
            }
            case "SWARM" -> {
                // Crías del Cataclismo: creepers cargados que van a por los jugadores y EXPLOTAN (ahí mueren).
                // Su explosión no daña al jefe original y no rompe bloques.
                // Args: cantidad : segundos de mecha : radio de explosión
                int count = Math.max(1, Math.min(6, (int) arg(a, 0, 3)));
                int fuse = Math.max(1, (int) arg(a, 1, 3));
                double power = Math.max(1, Math.min(4, arg(a, 2, 3)));
                // Tope de mini-jefes vivos por jefe: sin esto una pelea larga podía acumular
                // decenas de creepers cargados y cada uno explota con su propio barrido.
                int room = MAX_MINIONS - minionsAlive(boss);
                if (room <= 0) return true; // ya está a tope: se reinicia la recarga sin spamear
                // Sin hueco en el pozo tampoco se invoca: se espera a la próxima recarga en vez
                // de reintentar cada tick con su búsqueda de suelo.
                if (plugin.events().poolFull()) return true;
                count = Math.min(count, room);
                int spawned = 0;
                for (int i = 0; i < count; i++) {
                    Player victim = near.get(rnd.nextInt(near.size()));
                    Location loc = plugin.events().nearPlayer(victim);
                    if (loc == null) continue;
                    if (spawnMini(loc, fuse, power, victim)) spawned++;
                }
                if (spawned == 0) return true; // Sin suelo seco: respetar la recarga.
                w.playSound(boss.getLocation(), Sound.ENTITY_CREEPER_PRIMED, 1.5f, 0.7f);
                if (plugin.events().particles()) w.spawnParticle(Particle.SMOKE, boss.getLocation().add(0, 1, 0), 40, 1, 1, 1, 0.05);
                return true;
            }
            case "ROAR" -> {
                // Rugido: aplica un efecto (por defecto oscuridad) y aturde en área
                double radius = arg(a, 0, 16);
                String eff = a.args().length > 1 ? a.args()[1] : "darkness";
                int secs = (int) arg(a, 2, 6);
                int amp = (int) arg(a, 3, 0);
                PotionEffectType type = Reg.effect(eff);
                if (type == null) return false;
                List<Player> hit = nearbyPlayers(boss, radius);
                if (hit.isEmpty()) return false;
                for (Player p : hit) p.addPotionEffect(new PotionEffect(type, secs * 20, amp));
                w.playSound(boss.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 2f, 0.5f);
                if (plugin.events().particles()) w.spawnParticle(Particle.SONIC_BOOM, boss.getLocation().add(0, 1, 0), 1);
                if (plugin.events().particles()) w.spawnParticle(Particle.SOUL_FIRE_FLAME, boss.getLocation().add(0, 1, 0), 50, radius / 4, 1, radius / 4, 0.03);
                return true;
            }
            case "GUARD" -> {
                // Bloqueo con escudo: resistencia + absorción temporal y destello de partículas
                int secs = (int) arg(a, 0, 5);
                boss.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, secs * 20, 2));
                boss.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, secs * 20, 3));
                w.playSound(boss.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.5f, 1f);
                if (plugin.events().particles()) w.spawnParticle(Particle.ENCHANT, boss.getLocation().add(0, 1, 0), 40, 0.6, 0.8, 0.6, 0.4);
                return true;
            }
            case "SELF_HEAL" -> {
                // Regeneración del jefe (lo hace un saco de vida difícil de tumbar)
                double amount = arg(a, 0, 60);
                double max = Util.maxHealth(boss);
                if (boss.getHealth() >= max - 0.5) return false;
                boss.setHealth(Math.min(max, boss.getHealth() + amount));
                w.playSound(boss.getLocation(), Sound.ENTITY_WITHER_HURT, 1.4f, 0.5f);
                if (plugin.events().particles()) w.spawnParticle(Particle.HEART, boss.getLocation().add(0, 1.5, 0), 24, 0.7, 0.8, 0.7, 0.05);
                if (plugin.events().particles()) w.spawnParticle(Particle.SOUL, boss.getLocation().add(0, 1, 0), 30, 0.6, 0.8, 0.6, 0.03);
                return true;
            }
            default -> { return false; }
        }
    }

    // ------------------------------------------------------------------ daño y muerte

    public void addDamage(Entity boss, Player attacker, double amount) {
        Instance bi = alive.get(boss.getUniqueId());
        if (bi != null && amount > 0 && Double.isFinite(amount)) bi.damage.merge(attacker.getUniqueId(), amount, Double::sum);
    }

    // getKiller puede dar crédito por un golpe anterior aunque el daño final sea ambiental.
    // El causante incluye al tirador del proyectil y excluye el daño sin atacante.
    static Player finalAttacker(EntityDeathEvent event) {
        return event.getDamageSource().getCausingEntity() instanceof Player player ? player : null;
    }

    public void handleDeath(LivingEntity ent, EntityDeathEvent e) {
        Instance bi = alive.remove(ent.getUniqueId());
        if (bi == null) return;
        hideBar(bi);
        plugin.stats().recordBossDefeated();
        // Recuerda el último jefe caído en su mundo para el histórico y para el placeholder
        // %bloodmoon_bosses_defeated_session% (contador por sesión, no global).
        EventManager.Session ses = plugin.events().session(bi.world);
        if (ses != null) {
            ses.bossesDefeated++;
            ses.lastBossName = bi.def.name();
            ses.lastBossType = bi.def.type().name();
        }
        e.getDrops().clear();
        e.setDroppedExp(bi.def.exp());

        List<Map.Entry<UUID, Double>> top = new ArrayList<>(bi.damage.entrySet());
        top.sort((x, y) -> Double.compare(y.getValue(), x.getValue()));
        Player topPlayer = top.isEmpty() ? null : Bukkit.getPlayer(top.get(0).getKey());
        Player credited = finalAttacker(e);
        Player killer = credited != null ? credited : ent.getKiller();
        if (killer == null) killer = topPlayer;

        Location loc = ent.getLocation();
        if (bi.def.lootTable() != null) {
            boolean forceAll = plugin.getConfig().getBoolean("loot.direct-to-inventory", false);
            for (ItemStack it : plugin.loot().roll(bi.def.lootTable(), killer, bi.diff, false)) {
                // Nunca se entrega a un destinatario nulo: sin killer (ni top-damage) el loot cae al suelo.
                boolean direct = killer != null && (forceAll || plugin.loot().directToInventory(plugin.loot().rarityOf(it)));
                if (direct) plugin.loot().giveOrDrop(killer, it);
                else plugin.loot().dropAt(loc, it);
            }
        }
        if (plugin.messages().announce("bosses", true)) {
            plugin.messages().world(ent.getWorld(), "boss.killed", "boss", bi.def.name(),
                    "player", credited != null ? credited.getName() : "?");
            if (!top.isEmpty()) {
                plugin.messages().world(ent.getWorld(), "boss.top-header");
                for (int i = 0; i < Math.min(3, top.size()); i++) {
                    String nm = Bukkit.getOfflinePlayer(top.get(i).getKey()).getName();
                    plugin.messages().world(ent.getWorld(), "boss.top-line", "pos", String.valueOf(i + 1),
                            "player", nm == null ? "?" : nm, "damage", String.valueOf(Math.round(top.get(i).getValue())));
                }
            }
        }
        if (topPlayer != null && bi.def.topTable() != null) {
            var prize = plugin.loot().roll(bi.def.topTable(), topPlayer, bi.diff, false);
            for (ItemStack it : prize) plugin.loot().giveOrDrop(topPlayer, it);
            if (!prize.isEmpty()) topPlayer.sendMessage(plugin.messages().prefixed("boss.top-reward"));
        }
        if (ses != null) plugin.data().saveActive(ses);
        giveBossRewards(ent, bi, credited, topPlayer);
    }

    /** Comandos de recompensa del jefe (Boss.Rewards del config por mundo).
     *  Antes esa sección se leía pero nunca se ejecutaba: la documentación prometía
     *  comandos al matar al jefe y no pasaba nada. */
    void giveBossRewards(LivingEntity boss, Instance bi, Player credited, Player topPlayer) {
        var cfg = plugin.worldConfigs().get(bi.world.getName()).boss();
        if (!cfg.rewardsEnabled() || cfg.rewardCommands().isEmpty()) return;
        if (cfg.requirePlayerKiller() && credited == null) return;
        Player killer = credited != null ? credited : topPlayer;

        List<Player> targets = new ArrayList<>();
        switch (String.valueOf(cfg.rewardsMode()).toUpperCase(Locale.ROOT)) {
            case "ALL" -> targets.addAll(nearbyPlayers(boss, 40));
            case "TOP_DAMAGE" -> { if (topPlayer != null) targets.add(topPlayer); }
            default -> { if (killer != null) targets.add(killer); }
        }
        if (targets.isEmpty()) return;

        EventManager.Session ses = plugin.events().session(bi.world);
        // RewardOnce: una sola vez por evento de este mundo.
        if (cfg.rewardOnce() && ses != null) {
            if (ses.bossRewardGiven) return;
            ses.bossRewardGiven = true;
            plugin.data().saveActive(ses);
        }

        long start = ses != null ? ses.startMs : System.currentTimeMillis();
        long end = ses != null ? ses.endMs : start;
        dev.bloodmoonplus.survivor.RewardContext ctx = new dev.bloodmoonplus.survivor.RewardContext(
                bi.world, UUID.randomUUID().toString(), start, end,
                ses != null ? ses.participants.size() : 0,
                ses != null ? ses.deathCount : 0,
                ses != null ? ses.survivors() : 0,
                bi.def.name(), bi.def.type().name(),
                credited != null ? credited.getName() : "", credited != null ? credited.getUniqueId() : null,
                bi.world.getName(), boss.getX(), boss.getY(), boss.getZ(),
                boss.getHealth(), Util.maxHealth(boss));

        for (String raw : cfg.rewardCommands()) {
            var parsed = dev.bloodmoonplus.survivor.RewardContext.parse(raw);
            if (parsed == null) continue;
            switch (parsed.audience()) {
                case CONSOLE_PER_PLAYER -> {
                    for (Player p : targets) {
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), ctx.resolve(parsed.command(), p));
                    }
                }
                case PLAYER_EXEC -> {
                    for (Player p : targets) p.performCommand(ctx.resolve(parsed.command(), p));
                }
                default -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), ctx.resolve(parsed.command(), null));
            }
        }
    }

    private void hideBar(Instance bi) {
        for (Player p : Bukkit.getOnlinePlayers()) p.hideBossBar(bi.bar);
    }

    public int removeAll(World w) {
        return w == null ? 0 : removeAll(w.getName());
    }

    /** Igual que removeAll(World) pero por NOMBRE: la sesión puede guardar un World que ya no
     *  existe (mundo recargado) y la comparación por objeto no encontraba a sus jefes, así que
     *  sobrevivían al final del evento. */
    public int removeAll(String worldName) {
        if (worldName == null) return 0;
        int n = 0;
        for (Iterator<Instance> it = alive.values().iterator(); it.hasNext(); ) {
            Instance bi = it.next();
            if (bi.world == null || !bi.world.getName().equals(worldName)) continue;
            Entity ent = Bukkit.getEntity(bi.id);
            if (ent != null) ent.remove();
            hideBar(bi);
            it.remove();
            n++;
        }
        return n;
    }

    /** Snapshot del primer jefe vivo de CADA mundo, haya o no un evento en curso. Un jefe
     *  invocado a mano con /luna boss también debe aparecer en los placeholders. */
    public java.util.Map<String, dev.bloodmoonplus.placeholder.BossPlaceholderSnapshot> aliveSnapshots() {
        java.util.Map<String, dev.bloodmoonplus.placeholder.BossPlaceholderSnapshot> out = new java.util.LinkedHashMap<>();
        for (Instance bi : alive.values()) {
            if (bi.unloaded) continue;
            String wn = bi.world.getName();
            if (out.containsKey(wn)) continue;
            var snap = snapshot(bi);
            if (snap != null) out.put(wn, snap);
        }
        return out;
    }

    private dev.bloodmoonplus.placeholder.BossPlaceholderSnapshot snapshot(Instance bi) {
        Entity ent = Bukkit.getEntity(bi.id);
        if (!(ent instanceof LivingEntity le) || le.isDead() || !le.isValid()) return null;
        double maxHp = Util.maxHealth(le);
        String name = le.customName() != null
                ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(le.customName())
                : bi.def.name();
        return dev.bloodmoonplus.placeholder.BossPlaceholderSnapshot.fromEntity(
                le, maxHp, name, bi.source,
                dev.bloodmoonplus.placeholder.BossPlaceholderState.ALIVE);
    }
}
