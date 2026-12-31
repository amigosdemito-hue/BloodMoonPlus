package dev.bloodmoonplus;

import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;

/** La acción se resuelve por holder y casilla. Nunca se acepta el objeto del cursor. */
final class MoonMenus implements Listener {
    private final BloodMoonPlus plugin;
    private final Progression progress;
    private record Offer(String key, Material material, String name, String effect, int cost) {}
    private static final List<Offer> OFFERS = List.of(
            new Offer("apple",Material.GOLDEN_APPLE,"Manzana dorada","Recupera fuerzas",15),
            new Offer("hunger",Material.DIAMOND_SWORD,"Sed de sangre","Cura 15% del daño directo a la horda · 0,65 s",90),
            new Offer("execution",Material.NETHERITE_SWORD,"Veredicto","Daño +35% a enemigos lunares con 30% de vida o menos",120));

    private static final class View implements InventoryHolder {
        final Inventory inventory;
        final String menu;
        final int selected;
        final Map<Integer,String> bosses = new HashMap<>();
        int price;
        boolean done;
        View(String menu, int selected, String title) {
            this.menu = menu;
            this.selected = selected;
            inventory = Bukkit.createInventory(this, 54, Util.mini(title));
        }
        public Inventory getInventory() { return inventory; }
    }

    MoonMenus(BloodMoonPlus plugin, Progression progress) { this.plugin = plugin; this.progress = progress; }

    private ItemStack icon(Material type, String name, String... lines) {
        var item = new ItemStack(type);
        var meta = item.getItemMeta();
        meta.displayName(Util.item(name));
        meta.lore(Arrays.stream(lines).map(line -> Util.item("<gray>" + line)).toList());
        item.setItemMeta(meta);
        return item;
    }

    private int price(Offer offer) { return plugin.getConfig().getInt("invasion.shop."+offer.key,offer.cost); }

    void open(Player p, String menu, int selected) {
        boolean shop = menu.equals("tienda");
        View v = new View(menu, selected, shop ? "<dark_red>Fragmentos · " + progress.value(p,"balance") : "<dark_red>Bestiario carmesí");
        Inventory inv = v.inventory;
        if (shop && selected < 0) {
            for (int i = 0; i < OFFERS.size(); i++) {
                Offer o = OFFERS.get(i);
                inv.setItem(20+i*2, icon(o.material,"<gold>"+o.name, o.effect, price(o)+" fragmentos"));
            }
        } else if (shop) {
            Offer o = OFFERS.get(selected);
            v.price = price(o);
            inv.setItem(20, icon(Material.LIME_CONCRETE,"<green>Confirmar",o.name, v.price+" fragmentos"));
            inv.setItem(22, icon(o.material,"<gold>"+o.name,o.effect));
            inv.setItem(24, icon(Material.RED_CONCRETE,"<red>Cancelar"));
        } else {
            int slot = 10;
            for (var k : Mutations.Kind.values()) {
                if (slot == 17) slot = 19;
                inv.setItem(slot++, icon(Material.ZOMBIE_HEAD,"<red>"+k.title,k.detail));
            }
            slot = 27;
            for (String id : plugin.bosses().ids()) {
                if (slot >= 45) break;
                var d = plugin.bosses().definition(id);
                var origin = plugin.bosses().origin(id);
                Material iconType = switch (origin) {
                    case NETHER -> Material.BLAZE_POWDER;
                    case END -> Material.ENDER_PEARL;
                    default -> Material.WITHER_SKELETON_SKULL;
                };
                v.bosses.put(slot, id);
                inv.setItem(slot++, icon(iconType, d.name() == null ? id : d.name(),
                        origin.title + " · " + id, "Vida base · "+d.health(), "Botín · "+d.lootTable(), "Ver habilidades"));
            }
        }
        inv.setItem(49, icon(Material.BARRIER,"<red>Cerrar"));
        p.openInventory(inv);
    }

    @EventHandler
    public void drag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof View) e.setCancelled(true);
    }

    @EventHandler
    public void click(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof View v)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || v.done || !e.isLeftClick() || e.isShiftClick()) return;
        int slot = e.getRawSlot();
        if (slot < 0 || slot >= v.inventory.getSize() || v.inventory.getItem(slot) == null) return;
        v.done = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline() || p.getOpenInventory().getTopInventory().getHolder() != v) return;
            if (slot == 49 || !p.hasPermission("bloodmoon.use")) { p.closeInventory(); return; }
            if (v.menu.equals("bestiario")) {
                if (v.bosses.containsKey(slot)) {
                    var def = plugin.bosses().definition(v.bosses.get(slot));
                    p.closeInventory();
                    if (def != null) {
                        p.sendMessage(Util.mini(def.name()));
                        plugin.loot().showRewards(p, "Botín del jefe", def.lootTable());
                        plugin.loot().showRewards(p, "Mayor daño", def.topTable());
                        for (var a : def.abilities()) p.sendMessage(a.type() + " · " + a.cooldown() + " s");
                    }
                } else {
                    p.sendMessage(v.inventory.getItem(slot).getItemMeta().lore().getFirst());
                    p.closeInventory();
                }
                return;
            }
            if (v.selected < 0) { open(p,v.menu,(slot-20)/2); return; }
            if (slot == 20) buy(p, OFFERS.get(v.selected), v.price);
            open(p,v.menu,-1);
        });
    }

    private void buy(Player p, Offer o, int quoted) {
        if (price(o) != quoted || !InvasionRules.canSpend(progress.value(p,"balance"),quoted)) {
            p.sendMessage("Precio actualizado o saldo insuficiente."); return;
        }
        int free = p.getInventory().firstEmpty();
        if (free < 0 || free >= p.getInventory().getStorageContents().length) { p.sendMessage("Necesitas un espacio libre."); return; }
        ItemStack product = new ItemStack(o.material);
        if (o.material != Material.GOLDEN_APPLE) {
            product = icon(o.material,"<red>"+o.name,o.effect);
            var meta = product.getItemMeta();
            meta.getPersistentDataContainer().set(progress.enchant,PersistentDataType.STRING,o.key);
            meta.setEnchantmentGlintOverride(true);
            product.setItemMeta(meta);
        }
        progress.add(p,"balance",-quoted);
        if (!plugin.data().saveNow()) {
            progress.add(p,"balance",quoted);
            p.sendMessage("Compra cancelada. No se pudo guardar el saldo.");
            return;
        }
        p.getInventory().setItem(free, product);
        p.sendMessage("Compra completada · "+o.name);
    }

    void close() {
        for (Player p : Bukkit.getOnlinePlayers())
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof View) p.closeInventory();
    }
}
