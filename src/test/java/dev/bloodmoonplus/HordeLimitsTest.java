package dev.bloodmoonplus;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HordeLimitsTest {
    final HordeLimits limits = new HordeLimits(5, 15, 50, 35, 12, 20);
    final HordeLimits.State state = new HordeLimits.State();
    final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();

    private int wave(UUID id) {
        int n = state.next(id, limits);
        if (n > 0) state.started(id);
        for (int i = 0; i < n; i++) state.spawned(id);
        return n;
    }

    @Test void individualWavesAdvanceOnlyOnSuccessAndStopAtFifty() {
        assertEquals(5, state.next(a, limits));
        for (int expected : new int[]{5, 7, 9, 11, 13, 5, 0}) assertEquals(expected, wave(a));
        assertEquals(5, wave(b));
        state.died(a);
        assertEquals(1, wave(a));
        state.recount(Map.of());
        assertEquals(15, wave(a));
        assertEquals(15, wave(a));
    }

    @Test void noServerCapForOneHundredPlayers() {
        int total = 0;
        for (int i = 0; i < 100; i++) {
            UUID id = UUID.randomUUID();
            for (int w = 0; w < 10; w++) total += wave(id);
            assertEquals(0, state.room(id, limits));
        }
        assertEquals(5000, total);
        assertEquals(5, wave(a));
    }

    @Test void threeActiveTeammatesHaveSeparateSharesAndRecoverWhenApart() {
        var team = List.of(new HordeLimits.Fighter(a,"red",-1,64,0),
                new HordeLimits.Fighter(b,"red",0,64,0), new HordeLimits.Fighter(c,"red",11,64,0));
        for (var p : team) state.hit(p.id(), 1000);
        state.regroup(team, 1001, limits);
        int total = 0;
        for (var p : team) {
            for (int w = 0; w < 8; w++) total += wave(p.id());
            assertEquals(0, state.room(p.id(), limits));
        }
        assertEquals(105, total);
        state.died(a);
        assertEquals(0, wave(b));
        assertEquals(1, wave(a));
        state.regroup(team.subList(1,3), 1002, limits);
        assertEquals(15, wave(a));
        assertEquals(0, wave(c));
    }

    @Test void teamAndCombatAndThreeDimensionalDistanceAreAllRequired() {
        var one = new HordeLimits.Fighter(a,"red",-1,64,0);
        var two = new HordeLimits.Fighter(b,"red",11,64,0);
        state.hit(a, 1000);
        state.regroup(List.of(one,two), 1001, limits);
        assertEquals(50, state.limit(a,limits));
        state.hit(b, 1002);
        for (var other : List.of(new HordeLimits.Fighter(b,"blue",0,64,0),
                new HordeLimits.Fighter(b,null,0,64,0), new HordeLimits.Fighter(b,"red",11,65,0),
                new HordeLimits.Fighter(b,"red",11.01,64,0), one)) {
            state.regroup(List.of(one,other), 1003, limits);
            assertEquals(50, state.limit(a,limits));
        }
        state.regroup(List.of(one,two), 20999, limits);
        assertEquals(35, state.limit(a,limits));
        state.regroup(List.of(one,two), 21000, limits);
        assertEquals(50, state.limit(b,limits));
    }

    @Test void separateDimensionsAndOversizeSettingsCannotLeakQuota() {
        var high = new HordeLimits(99, 99, 999, 999, 999, 20);
        assertEquals(15, state.next(a,high));
        assertEquals(35, high.grouped());
        assertEquals(12, high.radius());
        state.recount(Map.of(a, 51));
        assertEquals(0, state.room(a,high));
        assertEquals(50, new HordeLimits.State().room(a,high));
        assertEquals(20, new HordeLimits(5,15,20,35,12,20).grouped());
    }
}
