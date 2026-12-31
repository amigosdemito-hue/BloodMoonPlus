package dev.bloodmoonplus;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class DimensionalLootTest {
    private static final List<Dimension> WORLDS = List.of(Dimension.NETHER, Dimension.END);

    private static YamlConfiguration resource(String name) throws Exception {
        var y = new YamlConfiguration();
        y.load(new File("src/main/resources", name + ".yml"));
        return y;
    }

    private final YamlConfiguration profiles = resource("dimensions");
    private final YamlConfiguration data = resource("dimensional-loot");
    private final DimensionalLoot rewards = new DimensionalLoot(data, profiles);

    DimensionalLootTest() throws Exception {}

    @Test void allFortyItemsAreReachableAndIsolated() throws Exception {
        var base = resource("loot");
        rewards.validateBase(resource("items"), base);
        var items = rewards.items;
        var tables = rewards.tables;
        assertEquals(40, items.getKeys(false).size());
        assertEquals(24, tables.getKeys(false).size());
        for (Dimension d : WORLDS) {
            assertEquals(20, items.getKeys(false).stream().filter(id -> DimensionalLoot.region(id) == d).count());
        }
        Set<String> found = new HashSet<>();
        for (String table : tables.getKeys(false)) {
            assertEquals(1, tables.getInt(table + ".rolls"));
            assertEquals(1.0, tables.getDouble(table + ".drop-chance", 1));
            Set<String> rarities = new HashSet<>();
            double sum = 0;
            for (String key : List.of("entries", "guaranteed")) {
                for (var row : tables.getMapList(table + "." + key)) {
                    String item = row.get("item").toString();
                    found.add(item);
                    assertEquals(DimensionalLoot.region(table), DimensionalLoot.region(item));
                    assertNotNull(items.getString(item + ".name"));
                    Material.valueOf(items.getString(item + ".material"));
                    String rarity = items.getString(item + ".rarity");
                    assertTrue(base.contains("rarities." + rarity));
                    assertTrue(Util.range(row.get("amount"), 1, 1)[0] > 0);
                    if (key.equals("guaranteed")) continue;
                    assertTrue(rarities.add(rarity));
                    double weight = tables.getDouble(table + ".rarity-weights." + rarity);
                    assertTrue(weight > 0);
                    sum += weight;
                }
            }
            assertEquals(100.0, sum, 1e-9, table);
        }
        assertEquals(items.getKeys(false), found);
    }

    @Test void existingMobProfilesAndTaggedMobsUseTheirOwnTables() {
        Set<String> tables = new HashSet<>();
        Set<String> rareGear = new HashSet<>();
        for (Dimension d : WORLDS) {
            for (var row : profiles.getMapList(d.key + ".mobs")) {
                String type = row.get("type").toString();
                String name = row.get("name").toString();
                String expected = row.get("loot-table").toString();
                assertTrue(tables.add(expected));
                assertEquals(expected, rewards.mob(d, type, name, null));
                assertEquals(expected, rewards.mob(d, type, name, "mob_elite"));
                assertEquals(expected, rewards.mob(d, type, null, expected));
                assertEquals(expected, rewards.mob(d, type, name, "end_top_regente_del_vacio"));
                assertNull(rewards.mob(Dimension.SURFACE, type, name, expected));
                assertTrue(rareGear.add(entry(expected, "RARO")));
            }
            assertEquals(d.key + "_mob_horda", rewards.mob(d, "UNKNOWN", null, "mob_horde"));
        }
        assertEquals(10, rareGear.size());
        assertEquals("mob_horde", rewards.mob(Dimension.SURFACE, "ZOMBIE", null, "mob_horde"));
    }

    private String entry(String table, String rarity) {
        return rewards.tables.getMapList(table + ".entries").stream()
                .map(row -> row.get("item").toString())
                .filter(item -> rarity.equals(rewards.items.getString(item + ".rarity")))
                .findFirst().orElseThrow();
    }

    private String guaranteed(String table) {
        var rows = rewards.tables.getMapList(table + ".guaranteed");
        assertEquals(1, rows.size());
        return rows.getFirst().get("item").toString();
    }

    @Test void sixDistinctBossPrizesAndSixTopPrizes() {
        Set<String> unique = new HashSet<>();
        for (Dimension d : WORLDS) {
            var bosses = profiles.getConfigurationSection(d.key + ".bosses");
            for (String id : bosses.getKeys(false)) {
                String boss = rewards.boss(d, id, false, "boss_verdugo");
                String top = rewards.boss(d, id, true, "boss_top_damage");
                assertEquals(bosses.getString(id + ".loot-table"), boss);
                assertEquals(bosses.getString(id + ".top-damage-table"), top);
                assertEquals(boss, rewards.boss(d, id, false, top));
                assertEquals(top, rewards.boss(d, id, true, boss));
                assertNotNull(rewards.charm(d, guaranteed(boss)));
                assertTrue(unique.add(guaranteed(boss)));
                assertEquals(d.key + "_medalla", guaranteed(top));
                assertTrue(unique.add(entry(boss, "LEGENDARIO")));
                assertTrue(unique.add(entry(top, "MITICO")));
                assertEquals(20, rewards.tables.getInt(boss + ".rarity-weights.LEGENDARIO"));
                assertEquals(10, rewards.tables.getInt(top + ".rarity-weights.MITICO"));
                assertNull(rewards.boss(Dimension.SURFACE, id, false, boss));
            }
        }
        assertEquals(18, unique.size());
        assertEquals("boss_top_damage", rewards.boss(Dimension.SURFACE, "rey_zombi", true, "boss_top_damage"));
    }

    @Test void onlyOneLocalCharmIsActive() {
        String ward = "nether_amuleto_duque", fire = "nether_amuleto_sol", speed = "end_amuleto_matriarca";
        assertEquals(DimensionalLoot.Charm.WARD, rewards.equipped(Dimension.NETHER, ward, fire));
        assertEquals(DimensionalLoot.Charm.EMBERS, rewards.equipped(Dimension.NETHER, null, fire));
        assertEquals(DimensionalLoot.Charm.STRIDE, rewards.equipped(Dimension.END, fire, speed));
        assertEquals(DimensionalLoot.Charm.FURY, rewards.equipped(Dimension.END, "end_amuleto_regente", null));
        assertNull(rewards.equipped(Dimension.SURFACE, ward, speed));
        assertNull(rewards.equipped(Dimension.END, "end_medalla", fire));
    }

    @Test void rejectsCrossDimensionLootAndInheritance() {
        data.set("tables.nether_mob_guardia.entries", List.of(Map.of("item", "end_medalla")));
        assertThrows(IllegalArgumentException.class, () -> new DimensionalLoot(data, profiles));
        data.set("tables.nether_mob_guardia.entries", List.of(Map.of("item", "nether_sal")));
        data.set("tables.nether_mob_guardia.inherits", "mob_horde");
        assertThrows(IllegalArgumentException.class, () -> new DimensionalLoot(data, profiles));
    }

    @Test void rejectsBaseCollisionsAndLeaks() throws Exception {
        var items = resource("items");
        var loot = resource("loot");
        items.set("items.end_medalla", "duplicate");
        assertThrows(IllegalArgumentException.class, () -> rewards.validateBase(items, loot));
        items.set("items.end_medalla", null);
        loot.set("tables.mob_horde.guaranteed", List.of(Map.of("item", "nether_medalla")));
        assertThrows(IllegalArgumentException.class, () -> rewards.validateBase(items, loot));
    }
}
