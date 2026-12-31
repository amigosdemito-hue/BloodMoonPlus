package dev.bloodmoonplus.survivor;

import dev.bloodmoonplus.BloodMoonPlus;
import dev.bloodmoonplus.EventManager;
import dev.bloodmoonplus.Util;
import dev.bloodmoonplus.config.WorldConfig;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.*;

/**
 * Orquesta las recompensas de superviviente al final de un evento.
 * Respeta SurvivorPolicy del WorldConfig: MinimumParticipationSeconds, DisqualifyOnDeath y
 * DisqualifyOnWorldLeave. Solo se paga a jugadores online en el mundo del evento: no hay
 * buzón para entregar recompensas a quien está desconectado.
 */
public final class SurvivorManager {

    private final BloodMoonPlus plugin;

    public SurvivorManager(BloodMoonPlus plugin) {
        this.plugin = plugin;
    }

    /**
     * Procesa las recompensas al final del evento. Devuelve la lista de supervivientes elegibles.
     */
    public List<Player> processRewards(EventManager.Session s, boolean natural) {
        WorldConfig wc = plugin.worldConfigs().get(s.world.getName());
        WorldConfig.SurvivorPolicy policy = wc.survivor();
        if (!policy.enabled()) return List.of();
        // Las paradas manuales solo recompensan si event.reward-on-stop está activo; antes
        // esta comprobación ignoraba esa opción y los comandos de superviviente nunca se
        // ejecutaban al usar /luna stop (solo la tabla de loot legacy).
        if (!natural && !plugin.getConfig().getBoolean("event.reward-on-stop", false)) return List.of();

        long startMs = s.startMs;
        // En una parada manual s.endMs aún está en el futuro: la participación no puede contar
        // hasta el final previsto, tiene que cortarse en el momento real de la parada.
        long endMs = Math.min(s.endMs, System.currentTimeMillis());
        UUID sessionUuid = UUID.randomUUID();

        List<Player> eligible = new ArrayList<>();
        for (UUID id : s.participants) {
            Player p = Bukkit.getPlayer(id);
            // Ni los desconectados ni los que están en otro mundo pueden recibir la recompensa
            // (no hay motor async para pagarles), así que se omiten siempre. Las dos ramas
            // consultaban una opción y hacían lo mismo: eran código muerto.
            if (p == null || !p.isOnline()) continue;
            if (!p.getWorld().equals(s.world) || s.idle(id)) continue;
            if (p.getGameMode() != org.bukkit.GameMode.SURVIVAL && p.getGameMode() != org.bukkit.GameMode.ADVENTURE) continue;
            if (policy.disqualifyOnDeath() && s.died.contains(id)) {
                // Estas dos traducciones existían pero no se enviaban nunca: el jugador se
                // quedaba sin recompensa y sin saber por qué.
                plugin.messages().send(p, "event.survivor-disqualified-death");
                continue;
            }
            if (policy.disqualifyOnWorldLeave() && s.leftWorld.contains(id)) {
                plugin.messages().send(p, "event.survivor-disqualified-world-leave");
                continue;
            }
            // Participación real: desde que el jugador entró al evento hasta que terminó.
            long joined = s.joinedAtMs.getOrDefault(id, endMs);
            long participation = Math.max(0, (endMs - joined) / 1000);
            if (participation < policy.minParticipationSeconds()) {
                plugin.messages().send(p, "event.survivor-insufficient-participation");
                continue;
            }
            eligible.add(p);
        }

        if (eligible.isEmpty()) {
            if (plugin.messages().announce("survivors", false))
                plugin.messages().world(s.world, "event.survivors-none", "world", s.world.getName());
            return List.of();
        }

        // Mensaje de cabecera
        if (plugin.messages().announce("survivors", false))
            plugin.messages().world(s.world, "event.survivors-header", "world", s.world.getName());

        // Construir contexto base
        // Con la hora de entrada y las muertes de la sesión, los mensajes pueden usar
        // %participation_seconds%, %participation_percent%, %died% y %survived%.
        RewardContext base = new RewardContext(
                s.world, sessionUuid.toString(), startMs, endMs,
                s.participants.size(), s.deathCount, eligible.size(),
                "", "NONE", null, null, s.world.getName(),
                0, 0, 0, 0, 0,
                s.joinedAtMs, s.died);

        // Mensajes individuales
        for (Player p : eligible) {
            for (String msg : policy.messages()) {
                String resolved = base.resolve(msg, p);
                // Los mensajes del template usan colores legacy con '&' (estilo Reborn).
                p.sendMessage(Util.mini(Util.ampToSection(resolved)));
            }
        }

        // Comandos
        for (String raw : policy.commands()) {
            RewardContext.ParsedCommand pc = RewardContext.parse(raw);
            if (pc == null) continue;
            switch (pc.audience()) {
                case CONSOLE_ONCE, CONSOLE -> {
                    String resolved = base.resolve(pc.command(), null);
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), resolved);
                }
                case CONSOLE_PER_PLAYER -> {
                    for (Player p : eligible) {
                        String resolved = base.resolve(pc.command(), p);
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), resolved);
                    }
                }
                case PLAYER_EXEC -> {
                    for (Player p : eligible) {
                        String resolved = base.resolve(pc.command(), p);
                        p.performCommand(resolved);
                    }
                }
            }
        }
        return eligible;
    }
}
