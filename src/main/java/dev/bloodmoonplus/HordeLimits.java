package dev.bloodmoonplus;

import java.util.*;

/** Límites por dueño. Cada sesión conserva su propio recuento y progreso. */
record HordeLimits(int first, int waveMax, int solo, int grouped, int radius, int combatSeconds) {
    HordeLimits {
        waveMax = Math.clamp(waveMax, 1, 15);
        first = Math.clamp(first, 1, waveMax);
        solo = Math.clamp(solo, 1, 50);
        grouped = Math.clamp(grouped, 1, Math.min(35, solo));
        radius = Math.clamp(radius, 1, 12);
        combatSeconds = Math.max(1, combatSeconds);
    }

    record Fighter(UUID id, String team, double x, double y, double z) {
        boolean near(Fighter other, int radius) {
            double dx = x - other.x, dy = y - other.y, dz = z - other.z;
            return dx*dx + dy*dy + dz*dz <= radius*radius;
        }
    }

    private record Cell(String team, int x, int z) {}

    static final class State {
        private final Map<UUID, Integer> alive = new HashMap<>();
        private final Map<UUID, Integer> waves = new HashMap<>();
        private final Map<UUID, Long> lastHit = new HashMap<>();
        private final Set<UUID> together = new HashSet<>();

        void hit(UUID id, long now) { lastHit.put(id, now); }

        boolean fighting(UUID id, long now, HordeLimits limits) {
            Long hit = lastHit.get(id);
            return hit != null && now - hit < limits.combatSeconds * 1000L;
        }

        // Solo se comparan combatientes del mismo equipo en celdas vecinas del mismo mundo.
        void regroup(List<Fighter> fighters, long now, HordeLimits limits) {
            together.clear();
            lastHit.values().removeIf(hit -> now - hit >= limits.combatSeconds * 1000L);
            if (fighters.size() < 2) return;
            Map<Cell, List<Fighter>> cells = new HashMap<>();
            int radius = limits.radius;
            for (Fighter p : fighters) {
                if (p.team == null || !lastHit.containsKey(p.id)) continue;
                int x = (int) Math.floor(p.x / radius), z = (int) Math.floor(p.z / radius);
                cells.computeIfAbsent(new Cell(p.team, x, z), k -> new ArrayList<>()).add(p);
            }
            for (var entry : cells.entrySet()) {
                Cell c = entry.getKey();
                for (Fighter p : entry.getValue()) {
                    if (together.contains(p.id)) continue;
                    search:
                    for (int x = c.x - 1; x <= c.x + 1; x++) {
                        for (int z = c.z - 1; z <= c.z + 1; z++) {
                            for (Fighter other : cells.getOrDefault(new Cell(c.team, x, z), List.of())) {
                                if (!p.id.equals(other.id) && p.near(other, radius)) {
                                    together.add(p.id);
                                    together.add(other.id);
                                    break search;
                                }
                            }
                        }
                    }
                }
            }
        }

        int limit(UUID id, HordeLimits limits) {
            return together.contains(id) ? limits.grouped : limits.solo;
        }

        int room(UUID id, HordeLimits limits) {
            return Math.max(0, limit(id, limits) - alive.getOrDefault(id, 0));
        }

        int next(UUID id, HordeLimits limits) {
            int size = Math.min(limits.waveMax, limits.first + 2 * waves.getOrDefault(id, 0));
            return Math.min(room(id, limits), size);
        }

        void started(UUID id) { waves.compute(id, (key, n) -> n == null ? 1 : Math.min(7, n + 1)); }
        Map<UUID, Integer> progress() { return Map.copyOf(waves); }
        void restore(UUID id, int n) { waves.put(id, Math.clamp(n, 0, 7)); }

        void spawned(UUID id) { alive.merge(id, 1, Integer::sum); }
        void died(UUID id) { alive.computeIfPresent(id, (key, n) -> n > 1 ? n - 1 : null); }

        void recount(Map<UUID, Integer> counts) {
            alive.clear();
            alive.putAll(counts);
        }
    }
}
