package com.marketpulse.compute.rmi;

/** Calculs statistiques purs (sans état), testés sur des données connues. */
public final class Stats {

    private Stats() {
    }

    public static double mean(double[] x) {
        if (x.length == 0) {
            return Double.NaN;
        }
        double s = 0;
        for (double v : x) {
            s += v;
        }
        return s / x.length;
    }

    /** Écart-type d'échantillon (n - 1). NaN si moins de 2 valeurs. */
    public static double stdev(double[] x) {
        if (x.length < 2) {
            return Double.NaN;
        }
        double m = mean(x);
        double s = 0;
        for (double v : x) {
            s += (v - m) * (v - m);
        }
        return Math.sqrt(s / (x.length - 1));
    }

    /** Rendements logarithmiques ln(p[i] / p[i-1]). */
    public static double[] logReturns(double[] p) {
        if (p.length < 2) {
            return new double[0];
        }
        double[] r = new double[p.length - 1];
        for (int i = 1; i < p.length; i++) {
            r[i - 1] = Math.log(p[i] / p[i - 1]);
        }
        return r;
    }

    /** Corrélation de Pearson. NaN si tailles différentes, moins de 3 points ou variance nulle. */
    public static double pearson(double[] x, double[] y) {
        if (x.length != y.length || x.length < 3) {
            return Double.NaN;
        }
        double mx = mean(x);
        double my = mean(y);
        double sxy = 0;
        double sxx = 0;
        double syy = 0;
        for (int i = 0; i < x.length; i++) {
            double dx = x[i] - mx;
            double dy = y[i] - my;
            sxy += dx * dy;
            sxx += dx * dx;
            syy += dy * dy;
        }
        if (sxx == 0 || syy == 0) {
            return Double.NaN;
        }
        double r = sxy / Math.sqrt(sxx * syy);
        return Math.max(-1, Math.min(1, r));
    }

    /**
     * Rééchantillonne une série (secondes croissantes, prix) en {@code buckets} intervalles de
     * {@code bucketSec} secondes se terminant à {@code endSec} inclus : dernier prix connu dans chaque
     * intervalle, report du prix précédent si l'intervalle est vide, NaN avant la première donnée.
     */
    public static double[] resample(long[] seconds, double[] prices, long endSec, int bucketSec, int buckets) {
        double[] out = new double[buckets];
        long firstBucketStart = endSec - (long) buckets * bucketSec + 1;
        double carry = Double.NaN;
        int i = 0;
        // prix connu avant la fenêtre : sert de report pour le premier intervalle
        while (i < seconds.length && seconds[i] < firstBucketStart) {
            carry = prices[i];
            i++;
        }
        for (int b = 0; b < buckets; b++) {
            long bucketEnd = firstBucketStart + (long) (b + 1) * bucketSec - 1;
            while (i < seconds.length && seconds[i] <= bucketEnd) {
                carry = prices[i];
                i++;
            }
            out[b] = carry;
        }
        return out;
    }
}
