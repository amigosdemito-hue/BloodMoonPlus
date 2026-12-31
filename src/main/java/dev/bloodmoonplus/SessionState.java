package dev.bloodmoonplus;

import org.bukkit.Difficulty;
import org.bukkit.configuration.ConfigurationSection;

import java.util.*;

/** Estado de una Luna por mundo. Una cola vacía ya sorteada también es un estado válido. */
final class SessionState {
    private SessionState() {}

    static void write(ConfigurationSection data, String world, EventManager.Session s) {
        var out = data.createSection("active." + world);
        out.set("start", s.startMs);
        out.set("end", s.endMs);
        out.set("global", s.includeLateDimensions);
        out.set("difficulty", s.difficulty);
        if (s.originalDifficulty != null) out.set("original-difficulty", s.originalDifficulty.name());
        out.set("pending", s.pendingBosses.stream()
                .map(p -> Map.of("id", p.bossId(), "at", p.atMs())).toList());
        out.set("due", new ArrayList<>(s.dueBosses));
        out.set("reward-given", s.bossRewardGiven);
        out.set("deaths", s.deathCount);
        out.set("defeated", s.bossesDefeated);
        out.set("last-boss", s.lastBossName);
        out.set("last-type", s.lastBossType);
        out.set("participants", ids(s.participants));
        s.hordes.progress().forEach((id, waves) -> out.set("horde-waves." + id, waves));
        out.set("died", ids(s.died));
        out.set("left", ids(s.leftWorld));
        out.set("inactive", ids(s.activity.inactive));
    }

    private static List<String> ids(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).toList();
    }

    private static void readIds(ConfigurationSection in, String key, Set<UUID> to) {
        for (String raw : in.getStringList(key)) {
            try { to.add(UUID.fromString(raw)); }
            catch (IllegalArgumentException ignored) { /* no descartar los demás jugadores */ }
        }
    }

    static Difficulty original(ConfigurationSection in) {
        // Solo se fuerza la transición de Pacífico a Fácil.
        return in != null && "PEACEFUL".equals(in.getString("original-difficulty")) ? Difficulty.PEACEFUL : null;
    }

    /** Devuelve false para una sesión antigua que todavía no guardaba su calendario. */
    static boolean restore(ConfigurationSection in, EventManager.Session s) {
        if (in == null || in.getLong("start") != s.startMs) return false;
        s.originalDifficulty = original(in);
        s.bossRewardGiven = in.getBoolean("reward-given");
        s.deathCount = in.getInt("deaths");
        s.bossesDefeated = in.getInt("defeated");
        s.lastBossName = in.getString("last-boss", "");
        s.lastBossType = in.getString("last-type", "NONE");
        readIds(in, "participants", s.participants);
        var waves = in.getConfigurationSection("horde-waves");
        if (waves != null) for (String id : waves.getKeys(false)) {
            try { s.hordes.restore(UUID.fromString(id), waves.getInt(id)); }
            catch (IllegalArgumentException ignored) { /* ignorar UUID inválido */ }
        }
        readIds(in, "died", s.died);
        readIds(in, "left", s.leftWorld);
        readIds(in, "inactive", s.activity.inactive);
        if (!in.isList("pending")) return false;
        for (var row : in.getMapList("pending")) {
            if (row.get("id") instanceof String id && row.get("at") instanceof Number at)
                s.pendingBosses.add(new BossManager.Pending(id, at.longValue()));
        }
        s.dueBosses.addAll(in.getStringList("due"));
        return true;
    }

    record Totals(long deaths, int uniqueDeaths, int participants, int survivors) {}

    static Totals totals(Collection<EventManager.Session> sessions) {
        Set<UUID> players = new HashSet<>(), dead = new HashSet<>();
        long deaths = 0;
        for (var s : sessions) {
            players.addAll(s.participants);
            dead.addAll(s.died);
            deaths += s.deathCount;
        }
        int participants = players.size();
        players.removeAll(dead);
        return new Totals(deaths, dead.size(), participants, players.size());
    }
}
