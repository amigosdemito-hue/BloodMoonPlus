package dev.bloodmoonplus;

import org.bukkit.World;
import org.bukkit.entity.EntityType;

/** El entorno lo determina Paper, incluso si un mundo tiene un nombre personalizado. */
enum Dimension {
    SURFACE("", "Superficie", EntityType.SKELETON),
    NETHER("nether", "Nether", EntityType.BLAZE),
    END("end", "End", EntityType.ENDERMITE);

    final String key;
    final String title;
    final EntityType assault;

    Dimension(String key, String title, EntityType assault) {
        this.key = key;
        this.title = title;
        this.assault = assault;
    }

    static Dimension of(World world) { return from(world.getEnvironment()); }

    static Dimension from(World.Environment environment) {
        if (environment == World.Environment.NETHER) return NETHER;
        if (environment == World.Environment.THE_END) return END;
        return SURFACE;
    }

    boolean accepts(EntityType type) {
        return switch (this) {
            case NETHER -> type == EntityType.BLAZE || type == EntityType.PIGLIN || type == EntityType.PIGLIN_BRUTE
                    || type == EntityType.HOGLIN || type == EntityType.WITHER_SKELETON || type == EntityType.ZOMBIFIED_PIGLIN;
            case END -> type == EntityType.ENDERMAN || type == EntityType.ENDERMITE || type == EntityType.SHULKER;
            default -> true;
        };
    }
}
