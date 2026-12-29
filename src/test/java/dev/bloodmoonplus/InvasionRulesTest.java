package dev.bloodmoonplus;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InvasionRulesTest {
    @Test void waveCycle() {
        assertEquals(0, InvasionRules.phase(0));
        for (int i=1; i<=30; i++) assertEquals(i, InvasionRules.phase(i+30));
        assertEquals(1, InvasionRules.multiplier(30,.1,.5));
        assertEquals(1.1, InvasionRules.multiplier(31,.1,.5));
        assertEquals(1.5, InvasionRules.multiplier(301,.1,.5));
    }
    @Test void load() {
        assertEquals(16, InvasionRules.budget(16,20));
        assertEquals(8, InvasionRules.budget(16,17));
        assertEquals(4, InvasionRules.budget(16,15));
        assertEquals(1, InvasionRules.budget(-5,12));
        assertEquals(64, InvasionRules.budget(10000,20));
    }
    @Test void clock() {
        assertFalse(InvasionRules.night(12999));
        assertTrue(InvasionRules.night(13000));
        assertTrue(InvasionRules.night(22999));
        assertFalse(InvasionRules.night(23000));
    }
    @Test void reconnection() {
        assertEquals(0, InvasionRules.credit(0,500000));
        assertEquals(1000, InvasionRules.credit(500000,501000));
        assertEquals(2000, InvasionRules.credit(1,500000));
        assertEquals(0, InvasionRules.credit(500000,100000));
    }
    @Test void prices() {
        assertFalse(InvasionRules.canSpend(500,0));
        assertFalse(InvasionRules.canSpend(500,-1));
        assertFalse(InvasionRules.canSpend(89,90));
        assertTrue(InvasionRules.canSpend(90,90));
    }

    @Test void streakNeedsConsecutiveWinsOnSameClock() {
        assertEquals(1, InvasionRules.streak(-1,-1,99));
        assertEquals(3, InvasionRules.streak(200,200,2));
        assertEquals(1, InvasionRules.streak(300,200,2));
        assertEquals(1, InvasionRules.streak(100,-2,2));
    }

    @Test void saturatedHordeRespectsBothLimits() {
        int free = 1000;
        int[] players = new int[50];
        for (int wave=1; wave<=30; wave++) {
            for (int p=0; p<players.length; p++) {
                int count = CloseHorde.quota(free,50,40-players[p],16,2);
                players[p] += count;
                free -= count;
                assertTrue(players[p] <= 40);
                assertTrue(free >= 0);
            }
        }
        assertEquals(0,free);
    }
}
