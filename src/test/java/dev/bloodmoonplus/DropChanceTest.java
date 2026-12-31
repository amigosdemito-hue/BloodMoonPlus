package dev.bloodmoonplus;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.*;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DropChanceTest {
    private static YamlConfiguration resource(String name) throws Exception {
        var y = new YamlConfiguration();
        y.load(new File("src/main/resources", name + ".yml"));
        return y;
    }

    @Test void indexUsesRealTableRarityAndItemOdds() throws Exception {
        var plugin = mock(BloodMoonPlus.class);
        var items = mock(ItemFactory.class);
        var events = mock(EventManager.class);
        when(plugin.items()).thenReturn(items);
        when(plugin.events()).thenReturn(events);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(events.defaultTable()).thenReturn("mob_horde");
        when(events.mobTables()).thenReturn(Set.of("mob_horde", "mob_elite", "end_mob_custodio"));
        plugin.rewards = new DimensionalLoot(resource("dimensional-loot"), resource("dimensions"));
        var baseItems = resource("items").getConfigurationSection("items");
        Map<String, ItemFactory.ItemDef> definitions = new HashMap<>();
        for (var section : List.of(baseItems, plugin.rewards.items)) {
            for (String id : section.getKeys(false)) {
                definitions.put(id, new ItemFactory.ItemDef(id, null, id, List.of(),
                        Util.key(section.getString(id + ".rarity")), Map.of(), false, false, null));
            }
        }
        when(items.get(anyString())).thenAnswer(call -> definitions.get(call.getArgument(0, String.class)));
        var loot = new LootManager(plugin);
        loot.reload(resource("loot"));
        loot.indexChances();
        assertEquals("0.64%", loot.dropChance("espada_oxidada"));
        assertEquals("100%", loot.dropChance("nether_amuleto_duque"));
        assertEquals("20.00%", loot.dropChance("nether_reliquia_duque"));
        assertEquals("10.00%", loot.dropChance("end_mitico_regente"));
        assertEquals("0.50%", loot.dropChance("end_yelmo"));
        assertEquals("?", loot.dropChance("inexistente"));
    }

    @Test void consolationAccountsForMissesButNeverReplacesGuaranteedLoot() {
        var table = new LootManager.Table();
        table.dropChance = .5;
        var fallback = new LootManager.Entry("common", 1, new int[]{1,1}, 1);
        var odds = new HashMap<>(Map.of("common", .6, "rare", .2));
        LootManager.applyMobChance(table, odds, fallback);
        assertEquals(.9, odds.get("common"), 1e-9);
        assertEquals(.1, odds.get("rare"), 1e-9);
        table.guaranteed.add(fallback);
        LootManager.applyMobChance(table, odds, fallback);
        assertEquals(1.0, odds.get("common"));
    }
}
