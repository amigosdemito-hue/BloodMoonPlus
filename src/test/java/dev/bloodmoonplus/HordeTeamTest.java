package dev.bloodmoonplus;

import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HordeTeamTest {
    private Player player(World world, String name, double x) {
        var p = mock(Player.class);
        when(p.getWorld()).thenReturn(world);
        when(p.getName()).thenReturn(name);
        when(p.getUniqueId()).thenReturn(UUID.randomUUID());
        when(p.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(p.getLocation()).thenReturn(new Location(world, x, 64, 0));
        return p;
    }

    @Test void teamRequiresEffectiveHitsThenTrimsOnlyExcessAndReleasesQuota() {
        var plugin = mock(BloodMoonPlus.class);
        var world = mock(World.class);
        var session = new EventManager.Session(world, 0, 900000, 1);
        var events = spy(new EventManager(plugin));
        doReturn(session).when(events).session(world);
        when(plugin.events()).thenReturn(events);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.bosses()).thenReturn(new BossManager(plugin));
        plugin.mutations = mock(Mutations.class);
        var listener = new EventListener(plugin);
        Player a = player(world, "A", 0), b = player(world, "B", 12);
        when(world.getPlayers()).thenReturn(List.of(a,b));
        var scoreboard = mock(Scoreboard.class);
        var manager = mock(ScoreboardManager.class);
        when(manager.getMainScoreboard()).thenReturn(scoreboard);
        var team = mock(Team.class);
        when(team.getName()).thenReturn("red");
        when(scoreboard.getEntryTeam(anyString())).thenReturn(team);
        var data = mock(PersistentDataContainer.class);
        when(data.has(Keys.MOB, PersistentDataType.BYTE)).thenReturn(true);
        UUID owner = a.getUniqueId();
        when(data.get(Keys.OWNER, PersistentDataType.STRING)).thenReturn(owner.toString());
        var mobs = new ArrayList<LivingEntity>();
        for (int i=0; i<50; i++) {
            var mob = mock(LivingEntity.class);
            when(mob.getPersistentDataContainer()).thenReturn(data);
            when(mob.isValid()).thenReturn(true);
            when(mob.getWorld()).thenReturn(world);
            mobs.add(mob);
        }
        when(world.getLivingEntities()).thenReturn(mobs);
        var hit = mock(EntityDamageByEntityEvent.class);
        when(hit.getEntity()).thenReturn(mobs.getFirst());
        when(hit.getDamager()).thenReturn(a);
        when(hit.getFinalDamage()).thenReturn(2.0);
        var arrow = mock(Projectile.class);
        when(arrow.getShooter()).thenReturn(b);
        try (var server = mockStatic(Bukkit.class)) {
            server.when(Bukkit::getScoreboardManager).thenReturn(manager);
            server.when(() -> Bukkit.getPlayer(owner)).thenReturn(a);
            listener.onBossDamaged(hit);
            when(hit.getDamager()).thenReturn(arrow);
            when(hit.getFinalDamage()).thenReturn(0.0);
            listener.onBossDamaged(hit);
            assertEquals(50, events.countHordeAlive(world));
            when(hit.getFinalDamage()).thenReturn(1.0);
            listener.onBossDamaged(hit);
            assertEquals(35, events.countHordeAlive(world));
            assertFalse(events.room(a));
            assertTrue(events.room(b));
            for (int i=0; i<50; i++) verify(mobs.get(i), times(i<35 ? 0 : 1)).remove();
            mobs.subList(35,50).clear();
            when(b.getLocation()).thenReturn(new Location(world, 13, 64, 0));
            assertEquals(35, events.countHordeAlive(world));
            assertTrue(events.room(a));
            events.onHordeMobKilled(mobs.getFirst());
            assertEquals(34, session.aliveTotal);
        }
    }
}
