package com.marketpulse.compute.rmi;

import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.model.Mover;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.rmi.MarketAnalytics;
import com.marketpulse.compute.store.TickStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Implémentation RMI des calculs. Lit le {@link TickStore} pendant que le thread multicast l'alimente.
 * L'export RMI (port fixe 1100) est fait par ComputeServer, pas par héritage de UnicastRemoteObject.
 */
public class MarketAnalyticsImpl implements MarketAnalytics {

    /** Taille des intervalles de rééchantillonnage pour les corrélations (secondes). */
    public static final int CORRELATION_BUCKET_SEC = 5;
    public static final int MAX_WINDOW = 5000;

    private final TickStore store;

    public MarketAnalyticsImpl(TickStore store) {
        this.store = store;
    }

    private static int checkWindow(int window, int min) {
        if (window < min || window > MAX_WINDOW) {
            throw new IllegalArgumentException("Fenêtre invalide : " + window + " (entre " + min + " et " + MAX_WINDOW + ")");
        }
        return window;
    }

    @Override
    public double movingAverage(String symbol, int window) {
        checkWindow(window, 1);
        double[] p = store.lastPrices(Symbols.require(symbol), window);
        return p.length < window ? Double.NaN : Stats.mean(p);
    }

    @Override
    public double volatility(String symbol, int window) {
        checkWindow(window, 2);
        double[] p = store.lastPrices(Symbols.require(symbol), window + 1);
        if (p.length < window + 1) {
            return Double.NaN;
        }
        return Stats.stdev(Stats.logReturns(p)) * 100.0;
    }

    @Override
    public double correlation(String a, String b, int window) {
        checkWindow(window, 3);
        Symbols.require(a);
        Symbols.require(b);
        if (a.equals(b)) {
            return 1.0;
        }
        TickStore.Series sa = store.perSecond(a);
        TickStore.Series sb = store.perSecond(b);
        if (sa.size() == 0 || sb.size() == 0) {
            return Double.NaN;
        }
        long end = Math.max(sa.seconds()[sa.size() - 1], sb.seconds()[sb.size() - 1]);
        double[] pa = Stats.resample(sa.seconds(), sa.prices(), end, CORRELATION_BUCKET_SEC, window + 1);
        double[] pb = Stats.resample(sb.seconds(), sb.prices(), end, CORRELATION_BUCKET_SEC, window + 1);
        int first = 0;
        while (first < pa.length && (Double.isNaN(pa[first]) || Double.isNaN(pb[first]))) {
            first++;
        }
        double[] ra = Stats.logReturns(java.util.Arrays.copyOfRange(pa, first, pa.length));
        double[] rb = Stats.logReturns(java.util.Arrays.copyOfRange(pb, first, pb.length));
        return Stats.pearson(ra, rb);
    }

    /** Variation (%) depuis le premier tick de la séance, NaN si inconnue. */
    double changePct(String symbol) {
        Tick last = store.last(symbol);
        double open = store.sessionOpen(symbol);
        if (last == null || !(open > 0)) {
            return Double.NaN;
        }
        return (last.price() / open - 1) * 100.0;
    }

    @Override
    public Map<String, Double> sectorPerformance() {
        Map<String, Double> out = new LinkedHashMap<>();
        for (String sector : List.of(Symbols.SECTOR_TECH, Symbols.SECTOR_AI)) {
            double sum = 0;
            int n = 0;
            for (String s : Symbols.SECTORS.get(sector)) {
                double c = changePct(s);
                if (!Double.isNaN(c)) {
                    sum += c;
                    n++;
                }
            }
            out.put(sector, n == 0 ? Double.NaN : sum / n);
        }
        return out;
    }

    @Override
    public List<Mover> topMovers(int n) {
        if (n < 1) {
            throw new IllegalArgumentException("n doit être >= 1");
        }
        List<Mover> all = new ArrayList<>();
        for (String s : Symbols.ALL) {
            double c = changePct(s);
            if (!Double.isNaN(c)) {
                all.add(new Mover(s, store.sessionOpen(s), store.last(s).price(), c));
            }
        }
        all.sort(Comparator.comparingDouble(Mover::changePct).reversed());
        if (all.size() <= 2 * n) {
            return all;
        }
        List<Mover> out = new ArrayList<>(all.subList(0, n));
        out.addAll(all.subList(all.size() - n, all.size()));
        return out;
    }

    @Override
    public Map<String, Double> lastPrices() {
        Map<String, Double> out = new LinkedHashMap<>();
        for (String s : Symbols.ALL) {
            Tick t = store.last(s);
            if (t != null) {
                out.put(s, t.price());
            }
        }
        return out;
    }
}
