package dev.bloodmoonplus;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.List;

public final class EventListener implements Listener {
    private final BloodMoonPlus plugin;

    EventListener(BloodMoonPlus plugin) { this.plugin = plugin; }

    private static Entity source(Entity damager) {
        if (damager instanceof Projectile p && p.getShooter() instanceof Entity s) return s;
        return damager;
    }

    private String itemId(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return null;
        String id = stack.getItemMeta().getPersistentDataContainer().get(Keys.ITEM_ID, PersistentDataType.STRING);
        var def = plugin.items().get(id);
        return def != null && def.material() == stack.getType() ? id : null;
    }

    private DimensionalLoot.Charm equipped(Player player, World world) {
        if (player == null || !world.equals(player.getWorld()) || !plugin.events().isActive(world)) return null;
        Dimension d = Dimension.of(world);
        if (d == Dimension.SURFACE) return null;
        var inv = player.getInventory();
        return plugin.rewards.equipped(d, itemId(inv.getItemInOffHand()), itemId(inv.getItem(8)));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCharmKill(EntityDeathEvent e) {
        LivingEntity mob = e.getEntity();
        if (!EventManager.isTagged(mob)) return;
        Player player = mob.getKiller();
        if (player == null) return;
        var charm = equipped(player, mob.getWorld());
        if (charm == DimensionalLoot.Charm.EMBERS)
            player.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 120, 0));
        if (charm == DimensionalLoot.Charm.STRIDE)
            player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 120, 0));
    }

    /** Escala el daño de los mobs de la Luna de Sangre según dificultad y multiplicador propio. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMobDamage(EntityDamageByEntityEvent e) {
        Entity src = source(e.getDamager());
        if (src instanceof Player player && EventManager.isTagged(e.getEntity())
                && equipped(player, e.getEntity().getWorld()) == DimensionalLoot.Charm.FURY) {
            e.setDamage(e.getDamage() * 1.10);
        }
        if (!(src instanceof LivingEntity le) || !EventManager.isTagged(le)) return;
        if (e.getEntity() instanceof Player player && equipped(player, le.getWorld()) == DimensionalLoot.Charm.WARD)
            e.setDamage(e.getDamage() * 0.88);
        Double scale = le.getPersistentDataContainer().get(Keys.SCALE, PersistentDataType.DOUBLE);
        if (scale != null && scale != 1.0) e.setDamage(e.getDamage() * scale);
    }

    /**
     * Los mobs de la Luna no reciben daño de mobs hostiles: ni de otro mob de la horda, ni del
     * creeper que revienta al lado, ni de una flecha cruzada, ni del área de un jefe o de sus
     * esbirros, ni de un zombi natural que se cruce. Sin esto la horda se diezmaba sola antes de
     * llegar al jugador. Los jugadores y los mobs que no son hostiles (golem de hierro, golem de
     * nieve, lobo, mascotas) sí les hacen daño, como el entorno: lava, caída, ahogo.
     * Se mira la entidad que causó el daño (no la directa) para cubrir flechas y explosiones,
     * donde la fuente directa es la flecha o la explosión y no un mob.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHordeFriendlyFire(EntityDamageEvent e) {
        if (EventManager.isTagged(e.getEntity())
                && e.getDamageSource().getCausingEntity() instanceof Enemy) {
            e.setCancelled(true);
        }
    }

    /**
     * Un mob de la Luna que se transforma por vanilla (el caso típico: un zombi que se ahoga y
     * pasa a ahogado) genera una entidad NUEVA y pierde el PDC. Sin esto, el ahogado ya no era un
     * mob del evento: ni entraba en /luna stop ni lo borraba el final de la Luna de Sangre.
     * Aquí se le devuelve la marca, la vida escalada y el nombre.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void protectBossForm(EntityTransformEvent e) {
        if (plugin.bosses().isBoss(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTransform(EntityTransformEvent e) {
        if (!(e.getEntity() instanceof LivingEntity from) || !EventManager.isTagged(from)) return;
        for (Entity out : e.getTransformedEntities()) {
            if (out instanceof LivingEntity to) EventManager.copyHordeData(from, to);
        }
    }

    /**
     * Restos del evento en chunks que estaban descargados cuando terminó la Luna de Sangre.
     * removeTagged() solo recorre entidades cargadas, así que un mob (o un jefe) que estaba lejos
     * sobrevivía al final y volvía a atacar al cargarse la zona. Al cargar un chunk de un mundo ya
     * terminado se borra lo etiquetado; un jefe invocado a mano se respeta, porque lo gestiona
     * BossManager.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesUnload(EntitiesUnloadEvent event) {
        for (Entity entity : event.getEntities()) plugin.bosses().suspend(entity.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            if (entity instanceof LivingEntity) plugin.bosses().loaded(entity);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent e) {
        if (!plugin.events().needsSweep(e.getWorld())) return;
        plugin.events().sweepChunk(e.getChunk());
    }

    /**
     * El jefe creeper (cargado) no debe explosionar: moriría él mismo y rompería el terreno del
     * evento. Se desactiva el encendido y su amenaza viene de sus habilidades.
     */
    @EventHandler(ignoreCancelled = true)
    public void onPrime(ExplosionPrimeEvent e) {
        if (!(e.getEntity() instanceof org.bukkit.entity.Creeper c)) return;
        if (!plugin.bosses().isBoss(c)) return;
        e.setCancelled(true);
        c.setIgnited(false);
        c.setFuseTicks(0);
        c.setExplosionRadius(0);
    }

    /**
     * Bloquea el spawn de CUALQUIER Wither que no sea el jefe de la Luna de Sangre.
     * El jefe se distingue porque el plugin marca su spawn (BossManager.isSpawningBoss())
     * y le añade la etiqueta "bloodmoon_boss". Todo lo demás (jugadores, huevos, /summon,
     * granjas de soul sand+calaveras, otros plugins) queda cancelado en el origen.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onWitherSpawn(CreatureSpawnEvent e) {
        if (e.getEntityType() != EntityType.WITHER) return;
        if (!plugin.events().blockWitherSpawn()) return;
        if (BossManager.isSpawningBoss()) return; // es el jefe de la Luna
        if (e.getEntity().getScoreboardTags().contains("bloodmoon_boss")) return;
        e.setCancelled(true);
        Location loc = e.getLocation();
        if (loc.getWorld() == null) return;
        for (Player p : loc.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(loc) <= 48 * 48) {
                p.sendMessage(plugin.messages().prefixed("event.wither-blocked"));
            }
        }
    }

    @EventHandler
    public void onWorldLoad(org.bukkit.event.world.WorldLoadEvent event) {
        plugin.events().attachDimension(event.getWorld());
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortal(org.bukkit.event.entity.EntityPortalEvent e) {
        if (EventManager.isTagged(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onIgnite(org.bukkit.event.block.BlockIgniteEvent e) {
        if (plugin.events().protectTerrain() && e.getIgnitingEntity() != null
                && EventManager.isTagged(source(e.getIgnitingEntity()))) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockChange(org.bukkit.event.entity.EntityChangeBlockEvent e) {
        if (plugin.events().protectTerrain() && EventManager.isTagged(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMobExplode(EntityExplodeEvent e) {
        // Los mini-jefes de un jefe nunca rompen bloques, ni siquiera fuera de un evento: son
        // cebo ofensivo, no una herramienta de minería.
        if (e.getEntity().getScoreboardTags().contains(BossManager.MINION_TAG)) {
            e.blockList().clear();
            e.setYield(0f);
            return;
        }
        if (!plugin.events().protectTerrain()) return;
        World w = e.getLocation().getWorld();
        if (w == null || !plugin.events().isActive(w)) return;
        Entity ent = e.getEntity();
        Entity src = source(ent);
        if (src instanceof LivingEntity) {
            e.blockList().clear();
            e.setYield(0f);
        }
    }

    /** El jefe es inmune a TODA explosión: la suya propia, las de sus mini-jefes, TNT, camas y
     *  granadas. Así puede detonar con EXPLODE sin autodestruirse y las granjas de explosivos no
     *  lo matan por accidente. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBossExplosionDamage(org.bukkit.event.entity.EntityDamageEvent e) {
        var cause = e.getCause();
        if (cause != org.bukkit.event.entity.EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                && cause != org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) return;
        if (!plugin.bosses().isBoss(e.getEntity())) return;
        e.setCancelled(true);
    }

    /** Cuenta golpes efectivos, incluidos proyectiles, para distinguir compañeros activos. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBossDamaged(EntityDamageByEntityEvent e) {
        if (!(source(e.getDamager()) instanceof Player p)) return;
        boolean boss = plugin.bosses().isBoss(e.getEntity());
        if (boss) plugin.bosses().addDamage(e.getEntity(), p, e.getFinalDamage());
        if ((boss || EventManager.isTagged(e.getEntity())) && e.getFinalDamage() > 0
                && p.getWorld().equals(e.getEntity().getWorld())) plugin.events().recordCombat(p);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent e) {
        LivingEntity ent = e.getEntity();
        if (!EventManager.isTagged(ent)) return;
        plugin.events().onHordeMobKilled(ent);

        if (ent.getPersistentDataContainer().has(Keys.BOSS, PersistentDataType.STRING)) {
            plugin.bosses().handleDeath(ent, e);
            return;
        }

        Player killer = ent.getKiller();
        EventManager.Session s = plugin.events().session(ent.getWorld());
        if (killer != null && s != null) s.kills.merge(killer.getUniqueId(), 1, Integer::sum);

        if (!plugin.events().keepVanillaDrops()) e.getDrops().clear();

        if (killer == null && plugin.getConfig().getBoolean("loot.require-player-kill", true)) return;
        var pdc = ent.getPersistentDataContainer();
        // También cubre esbirros, transformaciones y criaturas anteriores a la actualización.
        Dimension dimension = Dimension.of(ent.getWorld());
        String table = plugin.rewards.mob(dimension, ent.getType().name(), null,
                pdc.get(Keys.TABLE, PersistentDataType.STRING));
        if (table == null) table = plugin.events().defaultTable();
        double diff = pdc.getOrDefault(Keys.DIFF, PersistentDataType.DOUBLE, 1.0);

        List<ItemStack> loot = plugin.loot().roll(table, killer, diff, true);
        Location loc = ent.getLocation();
        boolean forceAll = plugin.getConfig().getBoolean("loot.direct-to-inventory", false);
        for (ItemStack it : loot) {
            // Solo se entrega en el inventario si hay a quién dárselo (el que mató). Con
            // loot.direct-to-inventory va todo; si no, solo las rarezas ALTAS (raro en adelante).
            boolean direct = killer != null && (forceAll || plugin.loot().directToInventory(plugin.loot().rarityOf(it)));
            if (direct) plugin.loot().giveOrDrop(killer, it);
            else plugin.loot().dropAt(loc, it);
        }
    }

    /** BedNotAllowed: durante el evento de ese mundo no se puede dormir. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBedEnter(org.bukkit.event.player.PlayerBedEnterEvent e) {
        if (!plugin.events().isActive(e.getPlayer().getWorld())) return;
        if (plugin.worldConfigs().get(e.getPlayer().getWorld().getName()).bedNotAllowed()) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(plugin.messages().prefixed("bed-not-allowed"));
        }
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        EventManager.Session s = plugin.events().session(e.getEntity().getWorld());
        if (s != null) {
            s.dead.add(e.getEntity().getUniqueId());
            s.died.add(e.getEntity().getUniqueId());
            // Contador de MUERTES de jugadores para el histórico (s.kills son kills de mobs).
            s.deathCount++;
            plugin.data().saveActive(s);
            // Reglas por mundo (WorldConfig): perder inventario / experiencia al morir.
            var wc = plugin.worldConfigs().get(e.getEntity().getWorld().getName());
            if (wc.dyingLossesInventory()) e.getDrops().clear();
            if (wc.dyingLossesExperience()) e.setDroppedExp(0);
            // Rayo visual + anuncio inmersivo
            org.bukkit.World w = e.getEntity().getWorld();
            w.strikeLightningEffect(e.getEntity().getLocation());
            w.playSound(e.getEntity().getLocation(), org.bukkit.Sound.ENTITY_LIGHTNING_BOLT_IMPACT, 0.7f, 0.5f);
            // deathMessage() (Component) en lugar del getDeathMessage() deprecado: se serializa
            // con los códigos legacy de siempre, que Util.legacyToMini convierte al enviarlos.
            var death = e.deathMessage();
            String cause = death != null
                    ? net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
                            .legacySection().serialize(death)
                    : plugin.locales().get("event.death-cause-unknown");
            if (plugin.messages().announce("player-deaths", false))
                plugin.messages().world(w, "event.player-died", "player", e.getEntity().getName(), "cause", cause);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMobDeathAnnounce(EntityDeathEvent e) {
        // Anuncio aleatorio (no todos, para no spamear) cuando muere un mob de la horda
        if (!plugin.messages().announce("mob-kills", false)) return; // configurable: off por defecto
        if (!EventManager.isTagged(e.getEntity())) return;
        if (e.getEntity().getPersistentDataContainer().has(Keys.BOSS, PersistentDataType.STRING)) return; // bosses ya tienen su mensaje
        if (java.util.concurrent.ThreadLocalRandom.current().nextInt(5) != 0) return; // 1 de cada 5
        Player killer = e.getEntity().getKiller();
        if (killer == null) return;
        String mobName = e.getEntity().customName() != null
                ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(e.getEntity().customName())
                : e.getEntity().getType().name().toLowerCase().replace('_', ' ');
        plugin.messages().world(e.getEntity().getWorld(), "event.mob-slain", "player", killer.getName(), "mob", mobName);
    }

    /** Al reaparecer vuelve a ser objetivo de hordas y jefes; sigue descalificado
     *  de supervivientes por Session.died. Sin esto, morir una vez frenaba las hordas
     *  del jugador durante TODO el evento. */
    @EventHandler
    public void onPlayerRespawn(org.bukkit.event.player.PlayerRespawnEvent e) {
        EventManager.Session s = plugin.events().session(e.getPlayer().getWorld());
        if (s != null) s.dead.remove(e.getPlayer().getUniqueId());
    }

    /** Al cambiar de mundo, oculta la barra del evento del que se aleja (evita recorrer
     *  todos los jugadores online en cada tick de la barra). */
    @EventHandler
    public void onWorldChange(org.bukkit.event.player.PlayerChangedWorldEvent e) {
        World destination = e.getPlayer().getWorld();
        Dimension dimension = Dimension.of(destination);
        if (dimension != Dimension.SURFACE && plugin.events().isActive(destination))
            e.getPlayer().sendActionBar(Util.mini("<red>Luna de Sangre · " + dimension.title));
        EventManager.Session s = plugin.events().session(e.getFrom());
        if (s != null) {
            e.getPlayer().hideBossBar(s.bar);
            // SurvivorRewards.DisqualifyOnWorldLeave: abandonar el mundo del evento descalifica
            // de la recompensa de superviviente. La opción se leía pero nunca se aplicaba.
            s.activity.leave(e.getPlayer().getUniqueId());
            s.dead.remove(e.getPlayer().getUniqueId());
            s.leftWorld.add(e.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent e) {
        EventManager.Session s = plugin.events().session(e.getPlayer().getWorld());
        if (s != null) {
            s.dead.remove(e.getPlayer().getUniqueId());
            s.activity.leave(e.getPlayer().getUniqueId());
            // El histórico mantiene al participante aunque se desconecte.
            s.joinedAtMs.remove(e.getPlayer().getUniqueId());
        }
    }
}
