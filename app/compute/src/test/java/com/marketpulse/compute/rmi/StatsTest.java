package com.marketpulse.compute.rmi;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StatsTest {

    @Test
    void mean() {
        assertEquals(3.0, Stats.mean(new double[]{1, 2, 3, 4, 5}), 1e-12);
        assertTrue(Double.isNaN(Stats.mean(new double[0])));
    }

    @Test
    void sampleStdev() {
        // 2,4,4,4,5,5,7,9 : écart-type d'échantillon = sqrt(32/7)
        assertEquals(Math.sqrt(32.0 / 7), Stats.stdev(new double[]{2, 4, 4, 4, 5, 5, 7, 9}), 1e-12);
        assertTrue(Double.isNaN(Stats.stdev(new double[]{1})));
    }

    @Test
    void logReturns() {
        double[] r = Stats.logReturns(new double[]{100, 110, 99});
        assertEquals(Math.log(1.1), r[0], 1e-12);
        assertEquals(Math.log(0.9), r[1], 1e-12);
    }

    @Test
    void pearsonKnownValues() {
        assertEquals(1.0, Stats.pearson(new double[]{1, 2, 3, 4, 5}, new double[]{2, 4, 6, 8, 10}), 1e-12);
        assertEquals(-1.0, Stats.pearson(new double[]{1, 2, 3}, new double[]{3, 2, 1}), 1e-12);
        assertEquals(0.8, Stats.pearson(new double[]{1, 2, 3, 4, 5}, new double[]{2, 1, 4, 3, 5}), 1e-12);
        assertEquals(0.0, Stats.pearson(new double[]{1, 2, 3, 4}, new double[]{1, -1, -1, 1}), 1e-12);
        assertTrue(Double.isNaN(Stats.pearson(new double[]{1, 1, 1}, new double[]{1, 2, 3})));
        assertTrue(Double.isNaN(Stats.pearson(new double[]{1, 2}, new double[]{1, 2})));
    }

    @Test
    void resampleForwardFillsAndUsesLastPriceOfBucket() {
        long[] sec = {100, 101, 104, 112};
        double[] px = {1, 2, 3, 4};
        // 3 intervalles de 5 s finissant à 114 : [100..104], [105..109], [110..114]
        assertArrayEquals(new double[]{3, 3, 4}, Stats.resample(sec, px, 114, 5, 3));
        // fenêtre qui commence avant la première donnée : NaN puis valeurs
        assertArrayEquals(new double[]{Double.NaN, 3, 3, 4}, Stats.resample(sec, px, 114, 5, 4));
        // donnée avant la fenêtre reportée dans le premier intervalle
        assertArrayEquals(new double[]{4}, Stats.resample(sec, px, 117, 5, 1));
    }
}
