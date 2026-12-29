package dev.bloodmoonplus;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Las tablas dimensionales son independientes del catálogo base y nunca heredan de él. */
final class DimensionalLoot {
    final ConfigurationSection items;
    final ConfigurationSection tables;
    private final Map<String,String> mobNames = new HashMap<>();
    private final Map<String,Charm> charms = new HashMap<>();

    enum Charm { WARD, FURY, EMBERS, STRIDE }

    static DimensionalLoot load(BloodMoonPlus plugin) {
        var data = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "dimensional-loot.yml"));
        // El perfil incluido permite reconocer las variantes de instalaciones anteriores
        // sin reescribir el dimensions.yml personalizado del administrador.
        try (var in = Objects.requireNonNull(plugin.getResource("dimensions.yml"));
             var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return new DimensionalLoot(data, YamlConfiguration.loadConfiguration(reader));
        } catch (IOException e) {
            throw new IllegalStateException("No se pudieron leer los perfiles dimensionales", e);
        }
    }

    DimensionalLoot(ConfigurationSection data, ConfigurationSection bundled) {
        items = Objects.requireNonNull(data.getConfigurationSection("items"), "dimensional-loot.yml: falta items");
        tables = Objects.requireNonNull(data.getConfigurationSection("tables"), "dimensional-loot.yml: falta tables");
        for (String id : items.getKeys(false)) {
            if (region(id) == Dimension.SURFACE) throw new IllegalArgumentException("Objeto sin dimensión: " + id);
            String charm = items.getString(id + ".charm");
            if (charm != null) charms.put(id, Charm.valueOf(charm.toUpperCase(Locale.ROOT)));
        }
        for (String id : tables.getKeys(false)) {
            Dimension d = region(id);
            if (d == Dimension.SURFACE || tables.contains(id + ".inherits"))
                throw new IllegalArgumentException("Tabla dimensional no válida: " + id);
            for (String section : List.of("entries","guaranteed")) {
                for (var row : tables.getMapList(id + "." + section)) {
                    String item = Util.str(row,"item","");
                    if (region(item) != d || !items.isConfigurationSection(item))
                        throw new IllegalArgumentException("Objeto ajeno o inexistente: " + id + " → " + item);
                }
            }
        }
        for (Dimension d : List.of(Dimension.NETHER, Dimension.END)) {
            for (var m : bundled.getMapList(d.key + ".mobs")) {
                String key = d.key + "/" + m.get("type");
                String table = Util.str(m,"loot-table","");
                mobNames.put(key + "/" + m.get("name"), table);
                mobNames.putIfAbsent(key,table);
            }
        }
    }

    void validateBase(ConfigurationSection baseItems, ConfigurationSection baseLoot) {
        for (String id : items.getKeys(false)) {
            if (baseItems.contains("items." + id))
                throw new IllegalArgumentException("Objeto duplicado en items.yml y dimensional-loot.yml: " + id);
        }
        var base = baseLoot.getConfigurationSection("tables");
        if (base == null) return;
        for (String id : base.getKeys(false)) {
            String parent = base.getString(id + ".inherits");
            if (tables.contains(id) || (parent != null && tables.contains(parent)))
                throw new IllegalArgumentException("Tabla dimensional usada en loot.yml: " + id);
            for (String key : List.of("entries", "guaranteed")) {
                for (var row : base.getMapList(id + "." + key)) {
                    String item = Util.str(row, "item", "");
                    if (!item.isEmpty() && items.contains(item))
                        throw new IllegalArgumentException("Objeto dimensional en loot.yml: " + item);
                }
            }
        }
    }

    static Dimension region(String id) {
        if (id != null && id.startsWith("nether_")) return Dimension.NETHER;
        if (id != null && id.startsWith("end_")) return Dimension.END;
        return Dimension.SURFACE;
    }

    Charm charm(Dimension d, String id) {
        return id != null && region(id) == d ? charms.get(id) : null;
    }

    Charm equipped(Dimension d, String offhand, String ninth) {
        Charm first = charm(d, offhand);
        return first != null ? first : charm(d, ninth);
    }

    String mob(Dimension d, String type, String name, String requested) {
        if (d == Dimension.SURFACE) return requested != null && tables.contains(requested) ? null : requested;
        String base = d.key + "_mob_";
        if (requested != null && requested.startsWith(base) && tables.isConfigurationSection(requested)) return requested;
        String key = d.key + "/" + type;
        String id = mobNames.getOrDefault(key + "/" + name, mobNames.get(key));
        return id != null && tables.isConfigurationSection(id) ? id : base + "horda";
    }

    String boss(Dimension d, String id, boolean top, String requested) {
        if (d == Dimension.SURFACE) return requested != null && tables.contains(requested) ? null : requested;
        String prefix = d.key + (top ? "_top_" : "_jefe_");
        if (requested != null && requested.startsWith(prefix) && tables.isConfigurationSection(requested)) return requested;
        String local = prefix + id;
        return tables.isConfigurationSection(local) ? local : null;
    }
}
