package com.marketpulse.compute.rmi;

import com.marketpulse.common.model.Mover;
import com.marketpulse.common.model.Tick;
import com.marketpulse.compute.store.TickStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class MarketAnalyticsImplTest {

    private final TickStore store = new TickStore();
    private final MarketAnalyticsImpl a = new MarketAnalyticsImpl(store);
    private static final long T0 = 1_764_261_600_000L;

    private void add(String s, double p, long ts) {
        store.add(new Tick(s, p, 1, ts, 0, "FAKE"));
    }

    @Test
    void movingAverageOnKnownData() {
        for (int i = 1; i <= 10; i++) {
            add("NVDA", i, T0 + i);
        }
        assertEquals(8.0, a.movingAverage("NVDA", 5), 1e-12);   // (6+7+8+9+10)/5
        assertEquals(5.5, a.movingAverage("NVDA", 10), 1e-12);
        assertTrue(Double.isNaN(a.movingAverage("NVDA", 11)));   // pas assez de données
        assertThrows(IllegalArgumentException.class, () -> a.movingAverage("NVDA", 0));
        assertThrows(IllegalArgumentException.class, () -> a.movingAverage("XYZ", 5));
    }

    @Test
    void volatilityOnKnownData() {
        // rendements log alternés +1 %, -1 % : écart-type d'échantillon de [.01,-.01,.01,-.01] = sqrt(4e-4/3)
        double p = 100;
        add("AMD", p, T0);
        double[] r = {0.01, -0.01, 0.01, -0.01};
        for (int i = 0; i < r.length; i++) {
            p *= Math.exp(r[i]);
            add("AMD", p, T0 + i + 1);
        }
        assertEquals(Math.sqrt(4e-4 / 3) * 100, a.volatility("AMD", 4), 1e-9);
        assertTrue(Double.isNaN(a.volatility("AMD", 5)));
    }

    @Test
    void correlationOfProportionalReturnsIsOne() {
        Random rnd = new Random(1);
        double pa = 140;
        double pb = 120;
        for (int i = 0; i < 400; i++) {
            double r = rnd.nextGaussian() * 0.002;
            pa *= Math.exp(r);
            pb *= Math.exp(2 * r); // même mouvement amplifié : corrélation 1
            add("NVDA", pa, T0 + i * 1000L);
            add("AMD", pb, T0 + i * 1000L + 300); // pas au même instant : le rééchantillonnage aligne
        }
        assertEquals(1.0, a.correlation("NVDA", "AMD", 60), 1e-6);
        assertEquals(1.0, a.correlation("NVDA", "NVDA", 60));
    }

    @Test
    void correlationOfIndependentSeriesIsLow() {
        Random rnd = new Random(7);
        double pa = 140;
        double pb = 22;
        for (int i = 0; i < 3000; i++) {
            pa *= Math.exp(rnd.nextGaussian() * 0.002);
            pb *= Math.exp(rnd.nextGaussian() * 0.002);
            add("NVDA", pa, T0 + i * 1000L);
            add("INTC", pb, T0 + i * 1000L);
        }
        assertEquals(0.0, a.correlation("NVDA", "INTC", 500), 0.15);
    }

    @Test
    void correlationWithoutDataIsNaN() {
        assertTrue(Double.isNaN(a.correlation("NVDA", "AMD", 10)));
    }

    @Test
    void sectorPerformanceAndTopMovers() {
        add("AAPL", 100, T0);
        add("AAPL", 102, T0 + 1000);  // +2 %
        add("MSFT", 100, T0);
        add("MSFT", 99, T0 + 1000);   // -1 %
        add("NVDA", 100, T0);
        add("NVDA", 105, T0 + 1000);  // +5 %
        add("INTC", 100, T0);
        add("INTC", 97, T0 + 1000);   // -3 %
        add("AMD", 100, T0);
        add("AMD", 101, T0 + 1000);   // +1 %

        Map<String, Double> perf = a.sectorPerformance();
        assertEquals(0.5, perf.get("Tech"), 1e-9);  // (2 - 1) / 2
        assertEquals(1.0, perf.get("IA"), 1e-9);    // (5 - 3 + 1) / 3

        List<Mover> top = a.topMovers(2);
        assertEquals(List.of("NVDA", "AAPL", "MSFT", "INTC"), top.stream().map(Mover::symbol).toList());
        assertEquals(5.0, top.get(0).changePct(), 1e-9);
        assertEquals(5, a.topMovers(3).size()); // 5 symboles seulement : tous renvoyés
        assertEquals(105.0, a.lastPrices().get("NVDA"));
    }
}
