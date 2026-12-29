package dev.bloodmoonplus;

import java.util.*;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Tiempo acreditado por muestras en línea. Reconectar no acredita la ausencia. */
final class Participation {
    private final Map<UUID, Long> last = new HashMap<>(), played = new HashMap<>(), input = new HashMap<>();
    private final Map<UUID, Location> positions = new HashMap<>();
    final Set<UUID> inactive = new HashSet<>();

    void touch(UUID id) { input.put(id, System.currentTimeMillis()); }

    void leave(UUID id) {
        last.remove(id);
        positions.remove(id);
    }

    void sample(Player p, EventManager.Session s, long now, int timeout) {
        UUID id = p.getUniqueId();
        Location loc = p.getLocation();
        Location before = positions.put(id, loc);
        if (before == null || before.getYaw() != loc.getYaw() || before.getPitch() != loc.getPitch()
                || before.distanceSquared(loc) > .25) input.put(id, now);
        if (timeout > 0 && now - input.getOrDefault(id, now) >= timeout * 1000L && inactive.add(id))
            p.sendMessage("Has perdido la recompensa de supervivencia por inactividad.");
        long elapsed = InvasionRules.credit(last.getOrDefault(id, 0L), now);
        last.put(id, now);
        long total = played.merge(id, elapsed, Long::sum);
        s.joinedAtMs.put(id, now - total);
    }
}
