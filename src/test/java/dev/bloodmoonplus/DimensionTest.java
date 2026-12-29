package dev.bloodmoonplus;

import java.io.File;
import java.util.*;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DimensionTest {
    private static YamlConfiguration resource(String name) throws Exception {
        var y = new YamlConfiguration();
        y.load(new File("src/main/resources", name + ".yml"));
        return y;
    }

    @Test void environmentInsteadOfFolderName() {
        assertEquals(Dimension.NETHER, Dimension.from(World.Environment.NETHER));
        assertEquals(Dimension.END, Dimension.from(World.Environment.THE_END));
        assertEquals(Dimension.SURFACE, Dimension.from(World.Environment.NORMAL));
    }

    @Test void latePortalAndEmptyServer() {
        for (Dimension d : List.of(Dimension.NETHER, Dimension.END)) {
            assertTrue(ScheduleManager.includeWorld(true,true,true,false,d));
            assertFalse(ScheduleManager.includeWorld(true,true,false,false,d));
            assertFalse(ScheduleManager.includeWorld(true,false,true,false,d));
            assertTrue(ScheduleManager.includeWorld(false,true,false,false,d));
            assertTrue(ScheduleManager.includeWorld(true,true,true,true,d));
        }
        assertFalse(ScheduleManager.includeWorld(true,true,true,false,Dimension.SURFACE));
    }

    @Test void nativeVariantsAndAssaultWave() throws Exception {
        var config = resource("dimensions");
        for (Dimension d : List.of(Dimension.NETHER,Dimension.END)) {
            var list = config.getMapList(d.key + ".mobs");
            Set<String> names = new HashSet<>();
            Set<EntityType> types = new HashSet<>();
            for (var m : list) {
                var type = EntityType.valueOf(m.get("type").toString());
                assertTrue(d.accepts(type));
                assertTrue(names.add(m.get("name").toString()));
                assertTrue(Util.num(m,"weight",0)>0);
                types.add(type);
            }
            assertEquals(5,names.size());
            assertTrue(types.contains(d.assault));
            assertFalse(d.accepts(EntityType.ZOMBIE));
            assertFalse(d.accepts(EntityType.ENDER_DRAGON));
        }
    }

    @Test void bossesAreLocalScheduledAndHaveLoot() throws Exception {
        var config = resource("dimensions");
        var tables = resource("dimensional-loot").getConfigurationSection("tables");
        Set<String> ids = new HashSet<>(resource("bosses").getConfigurationSection("bosses").getKeys(false));
        for (Dimension d : List.of(Dimension.NETHER,Dimension.END)) {
            var bosses = config.getConfigurationSection(d.key + ".bosses");
            Set<String> scheduled = new HashSet<>();
            for (var row : config.getMapList(d.key + ".spawns")) {
                assertTrue(scheduled.add(row.get("boss").toString()));
                assertTrue(Util.num(row,"delay-seconds",0) > 0);
            }
            assertEquals(bosses.getKeys(false),scheduled);
            assertEquals(3,scheduled.size());
            for (var id : scheduled) {
                assertTrue(ids.add(id));
                var def = bosses.getConfigurationSection(id);
                assertTrue(d.accepts(EntityType.valueOf(def.getString("type"))));
                assertTrue(tables.contains(def.getString("loot-table")));
                assertTrue(tables.contains(def.getString("top-damage-table")));
                assertTrue(def.getDouble("health")>0);
                assertFalse(def.getStringList("abilities").isEmpty());
                for (String ability : def.getStringList("abilities")) {
                    String[] parts = ability.split(":");
                    assertTrue(Double.parseDouble(parts[1]) > 0);
                    if (parts[0].equals("SUMMON")) assertTrue(d.accepts(EntityType.valueOf(parts[3])));
                }
            }
        }
        assertEquals(16,ids.size());
    }
}
