package com.marketpulse.common.net;

import com.marketpulse.common.model.Heartbeat;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class HeartbeatMonitorTest {

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final HeartbeatMonitor mon = new HeartbeatMonitor(6000, now::get);

    private void hb(long seq) {
        mon.onHeartbeat(new Heartbeat("collector-finnhub", now.get(), seq, true));
    }

    @Test
    void offlineBeforeFirstHeartbeat() {
        assertFalse(mon.isOnline());
        assertEquals(-1, mon.millisSinceLast());
    }

    @Test
    void onlineWhileHeartbeatsArriveEvery2s() {
        for (int i = 1; i <= 10; i++) {
            hb(i);
            now.addAndGet(2000);
            assertTrue(mon.isOnline());
        }
    }

    @Test
    void offlineAfter6sOfSilence() {
        hb(1);
        now.addAndGet(5999);
        assertTrue(mon.isOnline(), "encore en ligne à 5,999 s");
        now.addAndGet(1);
        assertTrue(mon.isOnline(), "en ligne pile à 6 s");
        now.addAndGet(1);
        assertFalse(mon.isOnline(), "hors ligne au-delà de 6 s sans heartbeat");
        assertEquals(6001, mon.millisSinceLast());
    }

    @Test
    void transitionsAreReportedOnce() {
        assertNull(mon.pollTransition());          // hors ligne dès le départ : pas de changement
        hb(1);
        assertEquals(Boolean.TRUE, mon.pollTransition());
        assertNull(mon.pollTransition());
        now.addAndGet(7000);
        assertEquals(Boolean.FALSE, mon.pollTransition());
        assertNull(mon.pollTransition());
        hb(2);                                     // systemd a relancé le collecteur
        assertEquals(Boolean.TRUE, mon.pollTransition());
    }

    @Test
    void missedHeartbeatsCountedBySequence() {
        hb(1);
        hb(2);
        hb(5);
        assertEquals(2, mon.missedHeartbeats());
    }
}
