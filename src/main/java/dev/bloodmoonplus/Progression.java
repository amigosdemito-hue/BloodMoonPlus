package dev.bloodmoonplus;

import java.util.*;
import org.bukkit.*;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.*;
import dev.bloodmoonplus.EventManager.Session;

final class Progression implements Listener {
    private final BloodMoonPlus plugin;
    final NamespacedKey enchant;
    private final Map<Session, Round> rounds = new HashMap<>();
    private final MoonMenus menus;

    private static final class Round {
        int total;
        final Map<UUID,Integer> kills = new HashMap<>();
        boolean complete;
        Interaction hit;
        ItemDisplay chest;
        long expires;
        void remove() {
            if (hit != null) hit.remove();
            if (chest != null) chest.remove();
            hit = null;
            chest = null;
        }
    }

    Progression(BloodMoonPlus plugin) {
        this.plugin = plugin;
        enchant = new NamespacedKey(plugin, "crimson_enchant");
        menus = new MoonMenus(plugin, this);
        Bukkit.getPluginManager().registerEvents(menus, plugin);
    }

    void close() {
        rounds.values().forEach(Round::remove);
        menus.close();
    }

    private Round round(Session s) { return rounds.computeIfAbsent(s, ignored -> new Round()); }
    private String path(Player p) { return "profiles." + p.getUniqueId() + "."; }
    int value(Player p, String key) { return plugin.data().read(y -> y.getInt(path(p) + key)); }
    void add(Player p, String key, int amount) {
        String base = path(p);
        plugin.data().update(y -> {
            y.set(base + "name", p.getName());
            y.set(base + key, (int)Math.clamp((long)y.getInt(base + key) + amount, 0L, Integer.MAX_VALUE));
        });
    }

    private int goal(String key, int fallback) {
        return Math.max(1, plugin.getConfig().getInt("invasion." + key + "-kills", fallback));
    }

    void command(CommandSender sender, String name) {
        if (name.equals("top")) {
            var scores = new ArrayList<Map.Entry<String,Integer>>();
            plugin.data().read(y -> {
                var profiles = y.getConfigurationSection("profiles");
                if (profiles != null) for (String id : profiles.getKeys(false))
                    scores.add(Map.entry(profiles.getString(id + ".name", "?"), profiles.getInt(id + ".kills")));
                return scores.size();
            });
            sender.sendMessage(Util.mini("<gold>Top 10 · Bajas de la Luna"));
            scores.sort(Map.Entry.<String,Integer>comparingByValue().reversed());
            for (int i = 0; i < Math.min(10, scores.size()); i++)
                sender.sendMessage((i+1) + ". " + scores.get(i).getKey() + " · " + scores.get(i).getValue());
            return;
        }
        if (!(sender instanceof Player p)) { sender.sendMessage("Este comando requiere un jugador."); return; }
        switch (name) {
            case "stats" -> p.sendMessage(Util.mini("<gold>Fragmentos " + value(p,"balance") + " <gray>· Bajas "
                    + value(p,"kills") + " · Jefes " + value(p,"bosses") + " · Racha " + value(p,"streaks." + p.getWorld().getUID())));
            case "misiones" -> {
                var s = plugin.events().session(p.getWorld());
                if (s == null) { p.sendMessage("No hay Luna de Sangre en este mundo."); return; }
                Round r = round(s);
                p.sendMessage("Cacería personal · " + r.kills.getOrDefault(p.getUniqueId(), 0) + "/" + goal("personal",25) + " · +15 fragmentos");
                p.sendMessage("Defensa del mundo · " + r.total + "/" + goal("global",150) + " · +25 a cada colaborador presente");
            }
            default -> menus.open(p, name, -1);
        }
    }

    void wave(Session s, int phase, List<Player> targets) {
        String title = switch (phase) {
            case 5 -> "Invasión de élites";
            case 6,7,8,9 -> "Mutaciones";
            case 10 -> "Minijefes";
            case 15 -> "Oscuridad";
            case 20 -> switch (Dimension.of(s.world)) {
                case SURFACE -> "Ejército de esqueletos";
                case NETHER -> "Lluvia de ascuas";
                case END -> "Enjambre del vacío";
            };
            case 25 -> "Tormenta carmesí";
            case 30 -> "Capitanes";
            default -> "";
        };
        if (phase == 25) {
            s.stormUntilMs = System.currentTimeMillis() + 30000L;
            if (Dimension.of(s.world) == Dimension.SURFACE) {
                s.world.setStorm(true);
                s.world.setThundering(true);
            }
        }
        for (Player p : targets) {
            if (!title.isEmpty()) p.sendActionBar(Util.mini("<red>Oleada " + s.waveCount + " · " + title));
            if (phase == 15) p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 200, 0));
            if (phase == 25) {
                s.world.strikeLightningEffect(p.getLocation());
                p.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 120, 0));
            }
        }
        int interval = plugin.getConfig().getInt("invasion.supplies-every-waves", 5);
        if (interval <= 0 || s.waveCount % interval != 0) return;
        Collections.shuffle(targets);
        for (Player p : targets) {
            Location loc = plugin.events().nearPlayer(p);
            if (loc == null) continue;
            Round r = round(s);
            r.remove();
            r.expires = System.currentTimeMillis() + 60000;
            r.chest = s.world.spawn(loc.clone().add(0,.5,0), ItemDisplay.class);
            r.chest.setPersistent(false);
            r.chest.setItemStack(new ItemStack(Material.CHEST));
            r.chest.setGlowing(true);
            r.hit = s.world.spawn(loc, Interaction.class);
            r.hit.setPersistent(false);
            r.hit.setInteractionWidth(1.1f);
            r.hit.setInteractionHeight(1.1f);
            r.hit.customName(Util.mini("<gold>Suministros · Abrir"));
            r.hit.setCustomNameVisible(true);
            s.world.sendMessage(Util.mini("<gold>Suministros durante 60 s · " + loc.getBlockX() + " " + loc.getBlockY() + " " + loc.getBlockZ()));
            break;
        }
    }

    void tick(Session s, long now) {
        Round r = rounds.get(s);
        if (r != null && r.hit != null && (now >= r.expires || !r.hit.isValid())) r.remove();
    }

    @EventHandler(ignoreCancelled = true)
    public void openSupply(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        Session s = plugin.events().session(p.getWorld());
        Round r = rounds.get(s);
        if (r == null || r.hit == null || !r.hit.equals(e.getRightClicked())) return;
        e.setCancelled(true);
        if (!plugin.events().eligible(p,s) || System.currentTimeMillis() >= r.expires || p.getLocation().distanceSquared(r.hit.getLocation()) > 25) return;
        r.remove();
        add(p, "balance", 10);
        plugin.loot().giveOrDrop(p, new ItemStack(Material.GOLDEN_APPLE, 2));
        plugin.loot().giveOrDrop(p, new ItemStack(Material.COOKED_BEEF, 8));
        p.sendMessage("Suministros recogidos · +10 fragmentos");
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void kill(EntityDeathEvent e) {
        LivingEntity mob = e.getEntity();
        Player p = mob.getKiller();
        if (p == null || !EventManager.isTagged(mob) || mob.getScoreboardTags().contains("bmp_raised")) return;
        Session s = plugin.events().session(mob.getWorld());
        if (s == null || p.getWorld() != s.world || !plugin.events().eligible(p,s)) return;
        UUID id = p.getUniqueId();
        s.activity.touch(id);
        Round r = round(s);
        boolean boss = mob.getPersistentDataContainer().has(Keys.BOSS, PersistentDataType.STRING);
        add(p,"kills",1);
        if (boss) add(p,"bosses",1);
        int personal = r.kills.merge(id, 1, Integer::sum);
        int reward = boss ? 20 : 1;
        add(p,"balance",reward);
        if (boss || personal == 1)
            p.sendMessage("+" + reward + " fragmentos · /luna tienda · /luna misiones · /luna bestiario");
        if (personal == goal("personal",25)) {
            add(p,"balance",15);
            p.sendMessage("Cacería completada · +15 fragmentos");
        }
        if (++r.total >= goal("global",150) && !r.complete) {
            r.complete = true;
            for (Player member : s.world.getPlayers()) if (r.kills.containsKey(member.getUniqueId())
                    && plugin.events().eligible(member,s) && !s.idle(member.getUniqueId())) {
                add(member,"balance",25);
                member.sendMessage("Defensa completada · +25 fragmentos");
            }
        }
    }

    void finish(Session s, boolean natural) {
        Round r = rounds.remove(s);
        if (r != null) r.remove();
        if (!natural) return;
        long end = Math.min(System.currentTimeMillis(), s.endMs);
        String previous = "last-round." + s.world.getUID();
        long prior = plugin.data().read(y -> y.getLong(previous, -1));
        for (Player p : s.world.getPlayers()) {
            UUID id = p.getUniqueId();
            if (s.died.contains(id) || s.idle(id) || s.leftWorld.contains(id) || !s.participants.contains(id)
                    || !plugin.events().eligible(p,s) || end - s.joinedAtMs.getOrDefault(id,end)
                    < plugin.getConfig().getInt("invasion.streak-min-seconds",120) * 1000L) continue;
            String last = path(p) + "last." + s.world.getUID();
            String key = "streaks." + s.world.getUID();
            int streak = InvasionRules.streak(prior, plugin.data().read(y -> y.getLong(last,-2)), value(p,key));
            plugin.data().update(y -> { y.set(last, s.startMs); y.set(path(p)+key,streak); });
            int reward = 5 * Math.min(10,streak);
            add(p,"balance",reward);
            p.sendMessage("Sobreviviste · Racha " + streak + " · +" + reward + " fragmentos");
        }
        plugin.data().update(y -> y.set(previous, s.startMs));
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void combat(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity mob)
                || !EventManager.isTagged(mob) || !plugin.events().isActive(p.getWorld())) return;
        var s = plugin.events().session(p.getWorld());
        s.activity.touch(p.getUniqueId());
        var item = p.getInventory().getItemInMainHand();
        if (!item.hasItemMeta()) return;
        String power = item.getItemMeta().getPersistentDataContainer().get(enchant, PersistentDataType.STRING);
        if ("execution".equals(power) && mob.getHealth() <= Util.maxHealth(mob)*.3) e.setDamage(e.getDamage()*1.35);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void leech(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK
                || !EventManager.isTagged(e.getEntity()) || !plugin.events().isActive(p.getWorld())
                || e.getFinalDamage() <= 0 || p.isDead()) return;
        var item = p.getInventory().getItemInMainHand();
        if (!item.hasItemMeta()) return;
        var power = item.getItemMeta().getPersistentDataContainer().get(enchant, PersistentDataType.STRING);
        if ("hunger".equals(power)) {
            long now = System.currentTimeMillis();
            var s = plugin.events().session(p.getWorld());
            if (now - s.lastHeal.getOrDefault(p.getUniqueId(),0L) < 650) return;
            s.lastHeal.put(p.getUniqueId(),now);
            p.setHealth(Math.min(Util.maxHealth(p),p.getHealth() + Math.min(2,e.getFinalDamage()*.15)));
        }
    }
}
