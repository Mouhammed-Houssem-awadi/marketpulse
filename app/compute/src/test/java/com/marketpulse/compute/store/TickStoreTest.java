package com.marketpulse.compute.store;

import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.model.Tick;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class TickStoreTest {

    private static Tick t(String s, double p, long ts) {
        return new Tick(s, p, 1, ts, 0, "FAKE");
    }

    @Test
    void circularBufferKeepsLastValues() {
        TickStore st = new TickStore(5, 10);
        for (int i = 1; i <= 12; i++) {
            st.add(t("NVDA", i, i * 1000L));
        }
        assertArrayEquals(new double[]{8, 9, 10, 11, 12}, st.lastPrices("NVDA", 10));
        assertArrayEquals(new double[]{11, 12}, st.lastPrices("NVDA", 2));
        assertEquals(5, st.size("NVDA"));
        assertEquals(0, st.lastPrices("AAPL", 3).length);
    }

    @Test
    void perSecondSeriesKeepsLastPriceOfEachSecond() {
        TickStore st = new TickStore(100, 3);
        st.add(t("AMD", 1, 1000));
        st.add(t("AMD", 2, 1500)); // même seconde : remplace
        st.add(t("AMD", 3, 2000));
        st.add(t("AMD", 4, 3000));
        st.add(t("AMD", 5, 4000)); // capacité 3 : la seconde 1 sort
        TickStore.Series s = st.perSecond("AMD");
        assertArrayEquals(new long[]{2, 3, 4}, s.seconds());
        assertArrayEquals(new double[]{3, 4, 5}, s.prices());
    }

    @Test
    void unknownSymbolIgnoredOnWriteRejectedOnRead() {
        TickStore st = new TickStore();
        assertFalse(st.add(t("BTC", 1, 1)));
        assertThrows(IllegalArgumentException.class, () -> st.lastPrices("BTC", 1));
    }

    @Test
    void sessionOpenIsFirstTickOfTheDay() {
        TickStore st = new TickStore();
        long day1 = 1764261600000L; // 27/11/2025 16:40 New York
        st.add(t("TSM", 100, day1));
        st.add(t("TSM", 110, day1 + 60_000));
        assertEquals(100, st.sessionOpen("TSM"));
        st.add(t("TSM", 120, day1 + 24 * 3600_000L)); // lendemain
        assertEquals(120, st.sessionOpen("TSM"));
    }

    /**
     * Concurrence : 9 écrivains (un par symbole, comme le thread multicast mais en parallèle) et
     * 8 lecteurs (comme des appels RMI). Les prix d'un symbole sont strictement croissants : un lecteur
     * ne doit jamais voir une série non croissante (état incohérent) ni d'exception.
     */
    @Test
    void concurrentWritersAndReadersSeeConsistentData() throws Exception {
        TickStore st = new TickStore(1000, 600);
        int perSymbol = 50_000;
        ExecutorService pool = Executors.newFixedThreadPool(17);
        CountDownLatch go = new CountDownLatch(1);
        AtomicBoolean writing = new AtomicBoolean(true);
        List<Future<?>> writers = new ArrayList<>();
        for (String s : Symbols.ALL) {
            writers.add(pool.submit(() -> {
                go.await();
                for (int i = 1; i <= perSymbol; i++) {
                    st.add(t(s, i, i * 10L));
                }
                return null;
            }));
        }
        List<Future<Integer>> readers = new ArrayList<>();
        for (int r = 0; r < 8; r++) {
            readers.add(pool.submit(() -> {
                go.await();
                int checks = 0;
                while (writing.get()) {
                    for (String s : Symbols.ALL) {
                        double[] p = st.lastPrices(s, 200);
                        for (int i = 1; i < p.length; i++) {
                            if (p[i] != p[i - 1] + 1) {
                                throw new AssertionError(s + " incohérent : " + p[i - 1] + " puis " + p[i]);
                            }
                        }
                        TickStore.Series ser = st.perSecond(s);
                        for (int i = 1; i < ser.size(); i++) {
                            if (ser.seconds()[i] <= ser.seconds()[i - 1]) {
                                throw new AssertionError("série par seconde non croissante");
                            }
                        }
                        checks++;
                    }
                }
                return checks;
            }));
        }
        go.countDown();
        for (Future<?> w : writers) {
            w.get(60, TimeUnit.SECONDS);
        }
        writing.set(false);
        int totalChecks = 0;
        for (Future<Integer> r : readers) {
            totalChecks += r.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertTrue(totalChecks > 0);
        for (String s : Symbols.ALL) {
            assertEquals(perSymbol, st.last(s).price());
            assertEquals(1000, st.size(s));
        }
    }
}
