package dev.bloodmoonplus;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

final class Mutations implements Listener {
    enum Kind {
        VAMPIRE("Vampiro", "Se cura al herirte"),
        LIGHTNING("Fulminante", "Contraataca con rayos"),
        ARMOR("Acorazado", "Reduce un 35% del daño"),
        STALKER("Acechador", "Salta detrás de ti"),
        NECRO("Nigromante", "Revive un aliado cercano"),
        FIRE("Incendiario", "Prende fuego durante 3 s"),
        WEB("Tejedor", "Inmoviliza durante 2 s"),
        PLAGUE("Infectado", "Aplica un efecto negativo"),
        HUNTER("Cazador", "Rastrea incluso con invisibilidad"),
        CAPTAIN("Capitán carmesí", "Refuerza a sus aliados");
        final String title, detail;
        Kind(String title, String detail) { this.title = title; this.detail = detail; }
    }

    private static final String PREFIX = "bmp_kind_";
    private static final Kind[] TYPES = Kind.values();
    private final BloodMoonPlus plugin;

    Mutations(BloodMoonPlus plugin) { this.plugin = plugin; }

    static void copy(Entity from, Entity to) {
        for (String tag : from.getScoreboardTags()) if (tag.startsWith("bmp_")) to.addScoreboardTag(tag);
    }

    private Kind kind(Entity le) {
        for (String tag : le.getScoreboardTags()) if (tag.startsWith(PREFIX)) {
            try { return Kind.valueOf(tag.substring(PREFIX.length())); }
            catch (IllegalArgumentException ignored) { return null; }
        }
        return null;
    }

    void apply(LivingEntity m, EventManager.Session s, int phase, boolean first) {
        var c = plugin.getConfig();
        double factor = phase == 0 ? 1 : InvasionRules.multiplier(s.waveCount,
                c.getDouble("invasion.cycle-growth", .1), c.getDouble("invasion.max-growth", .5));
        boolean mini = phase == 10 && first;
        boolean elite = phase == 5 || mini;
        if (elite) factor *= mini ? 4 : 1.5;
        if (factor > 1) {
            var hp = m.getAttribute(Attribute.MAX_HEALTH);
            if (hp != null) {
                hp.setBaseValue(Math.min(1024, hp.getBaseValue() * factor));
                m.setHealth(hp.getValue());
            }
        }
        double chance = c.getDouble("invasion.mutation-chance", .2);
        if (!elite && phase != 30 && !(phase >= 6 && phase <= 9) && Math.random() >= chance) return;
        Kind k = phase == 30 || mini ? Kind.CAPTAIN : TYPES[ThreadLocalRandom.current().nextInt(TYPES.length)];
        mark(m, k, mini ? "☠ Minijefe · " : elite ? "Élite · " : "");
    }

    private void mark(LivingEntity m, Kind k, String prefix) {
        m.addScoreboardTag(PREFIX + k.name());
        var label = Util.mini("<red>" + prefix + k.title);
        if (Dimension.of(m.getWorld()) != Dimension.SURFACE && m.customName() != null)
            label = m.customName().append(Util.mini(" <gray>· ")).append(label);
        m.customName(label);
        m.setCustomNameVisible(true);
    }

    // Una sola pasada junto al recuento de la horda, sin temporizadores por criatura.
    void pulse(LivingEntity m, Player p) {
        Kind k = kind(m);
        if (k == null || m.isDead()) return;
        if (p == null || !p.getWorld().equals(m.getWorld()) || p.isDead()) return;
        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) return;
        double distance = m.getLocation().distanceSquared(p.getLocation());
        if (k == Kind.HUNTER && m instanceof Mob hunter && distance < 900) hunter.setTarget(p);
        if (k == Kind.STALKER && distance > 25 && distance < 256 && Math.random() < .25) {
            Location dest = p.getLocation().subtract(p.getLocation().getDirection().setY(0).multiply(3));
            if (EventManager.safeJump(dest, m.getType())) m.teleport(dest);
        }
        if (k == Kind.CAPTAIN) {
            for (Entity e : m.getNearbyEntities(5, 3, 5))
                if (e instanceof LivingEntity ally && EventManager.isTagged(e))
                    ally.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 55, 0, true, false));
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void armor(EntityDamageEvent event) {
        if (kind(event.getEntity()) == Kind.ARMOR) event.setDamage(event.getDamage() * .65);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void hit(EntityDamageByEntityEvent event) {
        if (event.getFinalDamage() <= 0) return;
        Entity attacker = event.getDamager();
        if (attacker instanceof Projectile shot && shot.getShooter() instanceof Entity source) attacker = source;
        if (attacker instanceof Player p && kind(event.getEntity()) == Kind.LIGHTNING && Math.random() < .15) {
            p.getWorld().strikeLightningEffect(p.getLocation());
            p.damage(5, event.getEntity());
        }
        if (!(attacker instanceof LivingEntity m) || !(event.getEntity() instanceof Player p)) return;
        Kind k = kind(m);
        if (k == null) return;
        switch (k) {
            case VAMPIRE -> { if (!m.isDead()) m.setHealth(Math.min(Util.maxHealth(m), m.getHealth() + event.getFinalDamage() * .5)); }
            case FIRE -> p.setFireTicks(Math.max(p.getFireTicks(), 60));
            case WEB -> {
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 8));
                if (plugin.events().particles()) p.spawnParticle(Particle.BLOCK, p.getLocation(), 12, .4, .5, .4, .01, Material.COBWEB.createBlockData());
            }
            case PLAGUE -> {
                var effects = List.of(PotionEffectType.WEAKNESS, PotionEffectType.HUNGER, PotionEffectType.POISON);
                p.addPotionEffect(new PotionEffect(effects.get(ThreadLocalRandom.current().nextInt(effects.size())), 80, 0));
            }
            default -> {}
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void revive(EntityDeathEvent event) {
        LivingEntity dead = event.getEntity();
        UUID owner = EventManager.ownerOf(dead);
        if (owner == null || plugin.bosses().isBoss(dead) || dead.getPersistentDataContainer().has(Keys.BOSS) || !EventManager.isTagged(dead) || dead.getScoreboardTags().contains("bmp_raised")
                || dead.getScoreboardTags().contains(EventManager.BOSS_TAG)
                || dead.getScoreboardTags().contains(BossManager.MINION_TAG)) return;
        var s = plugin.events().session(dead.getWorld());
        if (s == null) return;
        for (Entity ally : dead.getNearbyEntities(6, 4, 6)) {
            if (kind(ally) != Kind.NECRO || !ally.addScoreboardTag("bmp_spent")) continue;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Player p = Bukkit.getPlayer(owner);
                if (p == null || !p.getWorld().equals(s.world) || plugin.events().session(s.world) != s
                        || !plugin.events().eligible(p,s) || !plugin.events().room(p) || !ally.isValid()) return;
                Location site = plugin.events().nearPlayer(p);
                if (site == null || !EventManager.fits(site, dead.getType())) return;
                LivingEntity raised = plugin.events().spawnMinion(site, dead.getType(), s.difficulty, p);
                if (raised != null) raised.addScoreboardTag("bmp_raised");
            }, 30);
            break;
        }
    }

    boolean intercept(Player p, EventManager.Session s, boolean noGround) {
        if (EventManager.wet(p) || !plugin.events().eligible(p,s)) return false;
        Location here = p.getLocation();
        boolean flying = p.isGliding();
        boolean tower = noGround && here.getBlock().getRelative(0,-1,0).getType().isSolid()
                && here.getBlock().getLightFromSky() >= 12;
        boolean enclosed = false;
        if (!tower && !flying && here.getBlock().getLightFromSky() == 0) {
            for (int height = 2; height <= 5 && here.getBlockY()+height < here.getWorld().getMaxHeight(); height++)
                if (!here.getBlock().getRelative(0,height,0).isPassable()) { enclosed = true; break; }
        }
        if (!flying && !tower && !enclosed) return false;
        Dimension dimension = Dimension.of(s.world);
        if (dimension == Dimension.END) {
            // El End no tiene un volador pequeño nativo. El cazador dispara desde suelo firme.
            Location site = plugin.events().nearPlayer(p, EntityType.SHULKER);
            return site != null && hunter(s, p, site, EntityType.SHULKER, "Vigía del End · ");
        }
        EntityType type = dimension == Dimension.NETHER ? EntityType.BLAZE
                : flying || tower ? EntityType.PHANTOM : EntityType.VEX;
        for (int i = 0; i < (enclosed ? 24 : 12); i++) {
            double angle = i * Math.PI / 6;
            double radius = i < 12 ? 3 : 1.6;
            Location site = here.clone().add(Math.cos(angle)*radius, flying || tower ? 1 : 0, Math.sin(angle)*radius);
            if (!EventManager.fits(site, type)) continue;
            // Un perseguidor aéreo tampoco se crea sobre una superficie de agua.
            if (site.clone().subtract(0, 1, 0).getBlock().isLiquid()) continue;
            if (here.getWorld().getHighestBlockAt(site).isLiquid()) continue;
            return hunter(s, p, site, type, dimension == Dimension.NETHER ? "Ascua · "
                    : flying || tower ? "Aéreo · " : "Espectro · ");
        }
        return false;
    }

    private boolean hunter(EventManager.Session s, Player p, Location site, EntityType type, String label) {
        LivingEntity mob = plugin.events().spawnMinion(site, type, s.difficulty, p);
        if (mob == null) return false;
        mob.setPersistent(false);
        mark(mob, Kind.HUNTER, label);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (mob.isValid()) { plugin.events().onHordeMobKilled(mob); mob.remove(); }
        }, 400);
        return true;
    }
}
