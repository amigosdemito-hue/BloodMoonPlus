package dev.bloodmoonplus;

import org.bukkit.Difficulty;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SessionRegressionTest {
    private EventManager.Session session() {
        return new EventManager.Session(null, 1000, 900000, 1.0);
    }

    private EventManager.Session restart(EventManager.Session original) throws Exception {
        var yaml = new YamlConfiguration();
        SessionState.write(yaml, "nether", original);
        var disk = new YamlConfiguration();
        disk.loadFromString(yaml.saveToString());
        var result = session();
        assertTrue(SessionState.restore(disk.getConfigurationSection("active.nether"), result));
        return result;
    }

    @Test void typoNeverExpandsIntoGlobalStart() {
        var worlds = List.of("world", "world_nether", "x2");
        assertNull(BloodMoonCommand.parseStart(new String[]{"world_netherr", "20m"}, worlds));
        assertNull(BloodMoonCommand.parseStart(new String[]{"world", "world_nether"}, worlds));
        assertNull(BloodMoonCommand.parseStart(new String[]{"x1e999"}, worlds));
        assertNull(BloodMoonCommand.parseStart(new String[]{"0m"}, worlds));
        assertNull(BloodMoonCommand.parseStart(new String[]{}, worlds).world());
        assertEquals("x2", BloodMoonCommand.parseStart(new String[]{"x2"}, worlds).world());
        assertEquals(new BloodMoonCommand.StartArgs("world_nether", 3.0, 20),
                BloodMoonCommand.parseStart(new String[]{"20m", "world_nether", "x3"}, worlds));
    }

    @Test void queuedBossAndPendingTimersSurviveWithoutRerolling() throws Exception {
        var original = session();
        original.dueBosses.add("duque_del_bastion");
        original.pendingBosses.add(new BossManager.Pending("sol_de_escoria", 361000));
        original.pendingBosses.add(new BossManager.Pending("sire_de_ceniza", 721000));
        var restored = restart(original);
        new BossManager(null).tickSpawns(restored, 400000);
        assertEquals(List.of("duque_del_bastion", "sol_de_escoria"), restored.dueBosses);
        assertEquals(List.of(new BossManager.Pending("sire_de_ceniza", 721000)), restored.pendingBosses);
        restored.pendingBosses.clear();
        restored.dueBosses.clear();
        assertTrue(restart(restored).dueBosses.isEmpty());
        assertFalse(SessionState.restore(new YamlConfiguration(), session()));
    }

    @Test void deathAndDisqualificationsSurviveRestart() throws Exception {
        var s = session();
        UUID player = UUID.randomUUID();
        s.participants.add(player);
        s.died.add(player);
        s.deathCount = 2;
        s.activity.inactive.add(player);
        s.leftWorld.add(player);
        s.bossRewardGiven = true;
        var restored = restart(s);
        assertTrue(restored.died.contains(player));
        assertTrue(restored.dead.isEmpty());
        assertEquals(0, restored.survivors());
        assertEquals(2, restored.deathCount);
        assertTrue(restored.idle(player));
        assertTrue(restored.leftWorld.contains(player));
        assertTrue(restored.bossRewardGiven);
    }

    @Test void peacefulIsRestoredEvenIfMoonExpiredOffline() throws Exception {
        var s = session();
        s.originalDifficulty = Difficulty.PEACEFUL;
        World world = mock(World.class);
        when(world.getDifficulty()).thenReturn(Difficulty.EASY);
        EventManager.restoreOriginal(world, restart(s).originalDifficulty);
        verify(world).setDifficulty(Difficulty.PEACEFUL);
        when(world.getDifficulty()).thenReturn(Difficulty.HARD);
        EventManager.restoreOriginal(world, restart(s).originalDifficulty);
        verify(world, times(1)).setDifficulty(any());
        assertNull(restart(session()).originalDifficulty);
    }

    @Test void aerialHunterDoesNotConsumeWaveTenMiniBoss() {
        var b = new EventManager.Batch(session(), UUID.randomUUID(), 2, 10);
        assertTrue(b.canIntercept(false));
        b.started = true;
        b.remaining--;
        assertFalse(b.canIntercept(false));
        assertTrue(b.firstGround());
        assertFalse(b.firstGround());
        var last = new EventManager.Batch(session(), UUID.randomUUID(), 1, 10);
        assertFalse(last.canIntercept(false));
        assertTrue(last.canIntercept(true));
    }

    @Test void onePlayerInThreeWorldsCountsOnce() {
        var worlds = List.of(session(), session(), session());
        UUID visitor = UUID.randomUUID();
        worlds.forEach(w -> w.participants.add(visitor));
        assertEquals(new SessionState.Totals(0, 0, 1, 1), SessionState.totals(worlds));
        worlds.getFirst().participants.add(UUID.randomUUID());
        worlds.getFirst().died.add(visitor);
        worlds.getFirst().deathCount = 2;
        worlds.getLast().died.add(visitor);
        worlds.getLast().deathCount = 1;
        assertEquals(new SessionState.Totals(3, 1, 2, 1), SessionState.totals(worlds));
    }

    @Test void difficultyCommandFlushesBothWorldsImmediately(@TempDir File directory) {
        var plugin = mock(BloodMoonPlus.class);
        when(plugin.getDataFolder()).thenReturn(directory);
        var store = new DataStore(plugin);
        when(plugin.data()).thenReturn(store);
        var messages = mock(Messages.class);
        when(plugin.messages()).thenReturn(messages);
        var a = mock(World.class);
        var b = mock(World.class);
        when(a.getName()).thenReturn("world");
        when(b.getName()).thenReturn("end");
        var sessions = List.of(new EventManager.Session(a, 10, 20, 1), new EventManager.Session(b, 10, 20, 2));
        var command = new BloodMoonCommand(plugin);
        command.setDifficulty(mock(CommandSender.class), sessions, 3.5);
        command.setDifficulty(mock(CommandSender.class), List.of(sessions.getLast()), 2.5);
        var saved = new DataStore(plugin).active();
        assertEquals(3.5, saved.getDouble("world.difficulty"));
        assertEquals(2.5, saved.getDouble("end.difficulty"));
    }

    @Test void splitBatchesAdvanceOnceAndOnlyProgressSurvivesRestart() throws Exception {
        var s = session();
        var limits = new HordeLimits(5, 15, 50, 35, 12, 20);
        UUID id = UUID.randomUUID();
        var batch = new EventManager.Batch(s, id, 5, 1);
        assertEquals(5, s.hordes.next(id, limits));
        batch.markStarted();
        batch.markStarted();
        assertEquals(7, s.hordes.next(id, limits));
        s.hordes.recount(java.util.Map.of(id,50));
        var saved = restart(s);
        assertEquals(7, saved.hordes.next(id, limits));
        assertEquals(50, saved.hordes.room(id, limits));
    }
}
