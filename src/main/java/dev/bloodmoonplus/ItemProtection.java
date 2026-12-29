package dev.bloodmoonplus;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Protege los objetos de la Luna de Sangre.
 *
 * Reglas:
 *  - NO se pueden quitar encantamientos, maldiciones, efectos ni habilidades (ni el id del item).
 *  - SÍ se pueden AÑADIR encantamientos (mesa de encantamientos, yunques con libros, herrería).
 *  - SÍ se pueden renombrar.
 *
 * El grindstone es el único método vanilla para QUITAR encantamientos, así que ahí se anula el
 * resultado (el atajo de "ya no lleva maldiciones, lo limpio" no existe: la maldición se fue
 * del plugin en la 1.0.3, pero el objeto sigue sin poder desencantarse). En el yunque y en la
 * mesa de herrería, que solo pueden conservar o añadir, se repara el resultado por si alguna
 * combinación dejaba el objeto con menos encantamientos que el original.
 */
public final class ItemProtection implements Listener {

    private final BloodMoonPlus plugin;
    /** Aviso del grindstone con enfriamiento: el evento se dispara varias veces seguidas. */
    private final Map<UUID, Long> warned = new HashMap<>();
    /** Ranuras con una puesta al día ya encolada (uuid:slot): un solo clic dispara varios eventos. */
    private final Set<String> refreshQueued = new HashSet<>();

    ItemProtection(BloodMoonPlus plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGrindstone(PrepareGrindstoneEvent e) {
        ItemStack top = e.getInventory().getItem(0);
        ItemStack bottom = e.getInventory().getItem(1);
        boolean topMoon = plugin.items().isMoonItem(top);
        if (!topMoon && !plugin.items().isMoonItem(bottom)) return;
        ItemStack moon = topMoon ? top : bottom;
        ItemStack result = e.getResult();
        // Solo se anula cuando el resultado PIERDE encantamientos (que es cuando el grindstone
        // los quitaría). Antes se anulaba siempre, así que una pieza de la Luna sin
        // encantamientos tampoco se podía reparar en el grindstone sin motivo.
        if (result == null || result.getType().isAir()) return;
        if (!losesEnchants(moon, result) && !losesPower(top, result) && !losesPower(bottom, result)) return;
        e.setResult(null);
        if (e.getView().getPlayer() instanceof Player p) {
            long now = System.currentTimeMillis();
            if (now - warned.getOrDefault(p.getUniqueId(), 0L) < 3000L) return;
            if (warned.size() > 500) warned.values().removeIf(t -> now - t > 60_000L);
            warned.put(p.getUniqueId(), now);
            plugin.messages().send(p, "item.no-disenchant");
        }
    }

    /** ¿El resultado tiene menos encantamientos (o de menos nivel) que el original? Es la
     *  señal de que el grindstone los está quitando. */
    private boolean losesPower(ItemStack original, ItemStack result) {
        if (original == null || !original.hasItemMeta()) return false;
        var key = plugin.progress.enchant;
        var type = org.bukkit.persistence.PersistentDataType.STRING;
        String power = original.getItemMeta().getPersistentDataContainer().get(key, type);
        return power != null && !power.equals(result.getItemMeta().getPersistentDataContainer().get(key, type));
    }

    private static boolean losesEnchants(ItemStack original, ItemStack result) {
        if (original == null || result == null) return false;
        var om = original.getItemMeta();
        var rm = result.getItemMeta();
        if (om == null || rm == null) return false;
        for (var en : om.getEnchants().entrySet()) {
            if (rm.getEnchantLevel(en.getKey()) < en.getValue()) return true;
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAnvil(PrepareAnvilEvent e) {
        ItemStack base = e.getInventory().getItem(0);
        if (!plugin.items().isMoonItem(base)) return;
        ItemStack result = e.getResult();
        if (result == null) return;
        ItemStack fixed = plugin.items().applyGuarantees(base, result);
        if (fixed != null) e.setResult(fixed);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSmithing(PrepareSmithingEvent e) {
        ItemStack base = e.getInventory().getItem(1);
        if (!plugin.items().isMoonItem(base)) return;
        ItemStack result = e.getResult();
        if (result == null) return;
        ItemStack fixed = plugin.items().applyGuarantees(base, result);
        if (fixed != null) e.setResult(fixed);
    }

    /** Un objeto de la Luna recogido del suelo se pone al día ANTES de que entre al inventario:
     *  se edita el stack del item que está en el suelo, así que no se reescribe ninguna ranura
     *  del jugador ni el cursor. Antes había que reconectar o esperar a `/luna refresh`. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player)) return;
        ItemStack stack = e.getItem().getItemStack();
        if (!plugin.items().isMoonItem(stack)) return;
        if (plugin.items().refresh(stack)) e.getItem().setItemStack(stack);
    }

    /** Clic que deja el objeto en el inventario del jugador: se pone al día SOLO la ranura en la
     *  que queda, en el tick siguiente. El cursor no se toca (escribirlo a mitad de un clic
     *  desincroniza la pantalla del cliente) y no se recorre el inventario entero, así que el
     *  resto de ranuras no se reescribe nunca. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        boolean moonCurrent = plugin.items().isMoonItem(e.getCurrentItem());
        if (!moonCurrent && !plugin.items().isMoonItem(e.getCursor())) return;
        if (e.getClickedInventory() instanceof PlayerInventory) {
            refreshSlotsSoon(p, e.getView(), List.of(e.getRawSlot()));
            return;
        }
        // Clic en un cofre, Shulker o cofre del End: con un clic normal el objeto se queda en el
        // cursor (y ahí no se reescribe nada), pero con shift-clic o con la tecla de hotbar salta
        // al inventario del jugador y no hay forma barata de saber a qué ranura, así que en ese
        // caso se pone al día el inventario una vez. Es una acción suelta, no el clic de cada día.
        if (!moonCurrent) return;
        switch (e.getAction()) {
            case MOVE_TO_OTHER_INVENTORY, HOTBAR_SWAP, HOTBAR_MOVE_AND_READD -> refreshPlayerSoon(p);
            default -> { }
        }
    }

    /** Encola UNA puesta al día completa (inventario, armadura, mano secundaria y cofre del End)
     *  para el tick siguiente: el shift-clic desde un cofre ya ha terminado y así no se escribe
     *  inventario a mitad de un clic. */
    private void refreshPlayerSoon(Player p) {
        if (!refreshQueued.add(p.getUniqueId().toString())) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            refreshQueued.remove(p.getUniqueId().toString());
            if (p.isOnline()) plugin.items().refreshPlayer(p);
        });
    }

    /** Encola UNA puesta al día por ranura (slots crudos de la vista) para el tick siguiente:
     *  escribir el inventario a mitad de un clic desincroniza la pantalla del cliente, y un clic
     *  genera varios eventos seguidos. */
    private void refreshSlotsSoon(Player p, InventoryView view, List<Integer> rawSlots) {
        for (int raw : rawSlots) {
            if (raw < 0 || raw >= view.countSlots()) continue;
            String key = p.getUniqueId() + ":" + raw;
            if (!refreshQueued.add(key)) continue;
            Bukkit.getScheduler().runTask(plugin, () -> {
                refreshQueued.remove(key);
                if (!p.isOnline()) return;
                ItemStack it = view.getItem(raw);
                if (plugin.items().refresh(it)) view.setItem(raw, it);
            });
        }
    }

    /** Pone al día los objetos que el jugador ya tenía (incluso renombrados) con la definición
     *  actual de items.yml: encantamientos al día y sin la maldición de desaparición de la 1.0.2.
     *  Es seguro repetirlo en cada entrada.
     *
     *  Aquí había además una limpieza de los antiguos pasivos de item (1.0.2). Se retiró: aquellos
     *  pasivos duraban 7 segundos y los refrescaba el plugin, así que ya no queda ninguno vivo, y
     *  el filtro (durar más de una hora) solo podía borrar efectos legítimos de ExcellentEnchants
     *  (Dragon Heart, Night Vision...) nada más entrar. Los efectos de poción que llevan los
     *  objetos de la Luna son de ExcellentEnchants, no del sistema viejo. */
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (!plugin.items().migrateOnJoin()) return;
        // Un par de segundos después: el inventario del jugador ya está cargado del todo.
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (plugin.items().refreshPlayer(p) > 0) plugin.messages().send(p, "item.updated");
        }, 40L);
    }
}
