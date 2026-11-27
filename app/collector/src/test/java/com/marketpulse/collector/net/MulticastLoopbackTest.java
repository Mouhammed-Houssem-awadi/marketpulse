package com.marketpulse.collector.net;

import com.marketpulse.common.codec.TickCodec;
import com.marketpulse.common.model.Heartbeat;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.net.MulticastListener;
import com.marketpulse.common.net.SequenceTracker;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Émission / réception réelles sur la machine (TTL 0 : rien ne sort du poste). */
class MulticastLoopbackTest {

    @BeforeAll
    static void ttlZero() {
        System.setProperty("MP_MCAST_TTL", "0");
    }

    @AfterAll
    static void clean() {
        System.clearProperty("MP_MCAST_TTL");
    }

    @Test
    void publishedTicksAreReceivedWithIncreasingSequence() throws Exception {
        List<Tick> got = new CopyOnWriteArrayList<>();
        SequenceTracker tracker = new SequenceTracker();
        try (MulticastListener l = new MulticastListener("test", "239.255.71.1", 47101, f -> {
            Tick t = TickCodec.decode(f);
            tracker.onSequence(t.seq());
            got.add(t);
        }); MulticastPublisher pub = new MulticastPublisher("239.255.71.1", 47101)) {
            l.start();
            for (int i = 0; i < 50; i++) {
                pub.publish(new Tick("NVDA", 100 + i, 10, System.currentTimeMillis(), 0, "FAKE"));
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (got.size() < 50 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
        }
        assertEquals(50, got.size(), "ticks reçus");
        assertEquals(1, got.get(0).seq());
        assertEquals(50, got.get(49).seq());
        assertEquals(0, tracker.lost());
    }

    @Test
    void heartbeatsEmittedPeriodically() throws Exception {
        List<Heartbeat> got = new CopyOnWriteArrayList<>();
        try (MulticastListener l = new MulticastListener("hb", "239.255.71.2", 47102,
                f -> got.add(TickCodec.decodeHeartbeat(f)));
             HeartbeatEmitter hb = new HeartbeatEmitter("239.255.71.2", 47102, 200, "collector-test", () -> true)) {
            l.start();
            hb.start();
            Thread.sleep(1100);
        }
        assertTrue(got.size() >= 4, "heartbeats reçus : " + got.size());
        assertTrue(got.get(0).wsConnected());
        assertEquals("collector-test", got.get(0).sourceId());
    }
}
