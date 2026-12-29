package dev.bloodmoonplus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Geometría y límites independientes de Bukkit. */
final class CloseHorde {
    private CloseHorde() {}

    record Spot(int x, int y, int z) {}

    @FunctionalInterface
    interface Terrain {
        boolean dry(int x, int y, int z);
    }

    static List<Spot> sites(double x, double y, double z, double min, double max,
                            boolean swimming, Terrain terrain) {
        List<Spot> ring = new ArrayList<>(), shore = new ArrayList<>();
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y), cz = (int) Math.floor(z);
        max = Math.min(4, max);
        min = Math.max(1.5, Math.min(min, 3));
        for (int bx = cx - 4; bx <= cx + 4; bx++) {
            for (int bz = cz - 4; bz <= cz + 4; bz++) {
                double dx = bx + .5 - x, dz = bz + .5 - z;
                double horizontal = dx * dx + dz * dz;
                if (horizontal > max * max || horizontal < (swimming ? 2.25 : min * min)) continue;
                // Una sola posición por columna. Evitar pisos lejanos de una cueva.
                for (int i = 0; i <= 4; i++) {
                    int by = cy + (i % 2 == 0 ? -i / 2 : (i + 1) / 2);
                    double dy = by - y;
                    if (horizontal + dy * dy > max * max || !terrain.dry(bx, by, bz)) continue;
                    (horizontal >= min * min ? ring : shore).add(new Spot(bx, by, bz));
                    break;
                }
            }
        }
        Collections.shuffle(ring);
        Collections.shuffle(shore);
        ring.addAll(shore);
        return ring;
    }

    static int quota(int free, int players, int room, int wave, int minimum) {
        if (free <= 0 || room <= 0) return 0;
        int share = Math.max(minimum, free / Math.max(1, players));
        return Math.min(Math.min(free, room), Math.min(share, wave));
    }

    static boolean strike(java.util.Map<java.util.UUID, Long> timers, java.util.UUID id,
                          boolean exposed, long now, long delay) {
        if (!exposed) {
            timers.remove(id);
            return false;
        }
        long since = timers.computeIfAbsent(id, ignored -> now);
        if (now - since < delay) return false;
        timers.put(id, now);
        return true;
    }
}
