package dev.bloodmoonplus;

import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CloseHordeTest {
    @Test void flatGround() {
        for (int i = -50; i <= 50; i++) {
            double x = i * .17, z = i * -.37;
            var sites = CloseHorde.sites(x, 64, z, 3, 4, false, (a,b,c) -> b == 64);
            assertTrue(sites.size() >= 16);
            assertEquals(sites.size(), new HashSet<>(sites).size());
            for (var p : sites) {
                double d = Math.hypot(p.x() + .5 - x, p.z() + .5 - z);
                assertTrue(d >= 3 && d <= 4);
            }
        }
    }

    @Test void waterAndShore() {
        assertTrue(CloseHorde.sites(.5, 64, .5, 3, 4, true, (x,y,z) -> false).isEmpty());
        var shore = CloseHorde.sites(.5, 64, .5, 3, 4, true,
                (x,y,z) -> y == 65 && z == 0 && (x == 2 || x == 4));
        assertEquals(1, shore.size());
        assertEquals(2, shore.getFirst().x());
    }

    @Test void lightningResets() {
        var timers = new HashMap<UUID, Long>();
        var id = UUID.randomUUID();
        assertFalse(CloseHorde.strike(timers, id, true, 0, 3000));
        assertFalse(CloseHorde.strike(timers, id, true, 2999, 3000));
        assertTrue(CloseHorde.strike(timers, id, true, 3000, 3000));
        assertFalse(CloseHorde.strike(timers, id, true, 3100, 3000));
        assertTrue(CloseHorde.strike(timers, id, true, 6000, 3000));
        assertFalse(CloseHorde.strike(timers, id, false, 9000, 3000));
        assertFalse(CloseHorde.strike(timers, id, true, 10000, 3000));
    }

    @Test void limits() {
        assertEquals(16, CloseHorde.quota(1000, 50, 40, 16, 2));
        assertEquals(1, CloseHorde.quota(1000, 50, 1, 16, 2));
        assertEquals(0, CloseHorde.quota(1000, 50, 0, 16, 2));
        for (int free = 0; free <= 1000; free++) {
            int remaining = free;
            for (int i = 0; i < 50; i++) {
                remaining -= CloseHorde.quota(remaining, 50, 40, 16, 2);
                assertTrue(remaining >= 0);
            }
        }
    }
}
