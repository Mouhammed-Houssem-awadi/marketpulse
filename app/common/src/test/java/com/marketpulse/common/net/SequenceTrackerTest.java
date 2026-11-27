package com.marketpulse.common.net;

import org.junit.jupiter.api.Test;

import static com.marketpulse.common.net.SequenceTracker.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class SequenceTrackerTest {

    @Test
    void noLossWhenInOrder() {
        SequenceTracker t = new SequenceTracker();
        assertEquals(FIRST, t.onSequence(100));
        for (long s = 101; s <= 200; s++) {
            assertEquals(IN_ORDER, t.onSequence(s));
        }
        assertEquals(0, t.lost());
        assertEquals(101, t.received());
    }

    @Test
    void gapCountsLostPackets() {
        SequenceTracker t = new SequenceTracker();
        t.onSequence(1);
        t.onSequence(2);
        assertEquals(GAP, t.onSequence(6)); // 3, 4, 5 perdus
        assertEquals(3, t.lastGap());
        assertEquals(3, t.lost());
        t.onSequence(7);
        assertEquals(GAP, t.onSequence(10)); // 8, 9 perdus
        assertEquals(5, t.lost());
        assertEquals(5, t.received());
        assertEquals(50.0, t.lossRatePct(), 1e-9);
    }

    @Test
    void latePacketIsNotCountedTwice() {
        SequenceTracker t = new SequenceTracker();
        t.onSequence(100);
        t.onSequence(103); // 101, 102 perdus
        assertEquals(2, t.lost());
        assertEquals(LATE_OR_DUPLICATE, t.onSequence(101)); // finalement arrivé
        assertEquals(1, t.lost());
        assertEquals(1, t.late());
        assertEquals(103, t.lastSeq());
    }

    @Test
    void collectorRestartResetsSequence() {
        SequenceTracker t = new SequenceTracker();
        t.onSequence(50_000);
        t.onSequence(50_001);
        assertEquals(RESET, t.onSequence(1)); // le collecteur a redémarré
        assertEquals(IN_ORDER, t.onSequence(2));
        assertEquals(0, t.lost());
        assertEquals(1, t.resets());
    }

    @Test
    void concurrentUpdatesAreConsistent() throws Exception {
        SequenceTracker t = new SequenceTracker();
        Thread[] threads = new Thread[4];
        for (int i = 0; i < threads.length; i++) {
            final int k = i;
            threads[i] = new Thread(() -> {
                for (int j = 0; j < 10_000; j++) {
                    t.onSequence(1_000_000L * (k + 1) + j);
                }
            });
            threads[i].start();
        }
        for (Thread th : threads) {
            th.join();
        }
        assertEquals(40_000, t.received());
    }
}
