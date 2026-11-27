package com.marketpulse.collector.source;

import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.util.Logs;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * FAUX collecteur, UNIQUEMENT pour les tests locaux et l'intégration automatique (--source=fake).
 * Jamais activé par défaut ni dans les unités systemd. Ce n'est PAS un collecteur de secours.
 *
 * <p>Marche aléatoire géométrique avec un facteur marché commun, un facteur sectoriel (Tech / IA)
 * et un bruit propre : NVDA et AMD sont fortement corrélés, INTC l'est moins.</p>
 */
public class FakeSource implements TickSource {

    private static final Logger LOG = Logs.get(FakeSource.class);
    public static final String SOURCE = "FAKE";

    private static final Map<String, Double> START = Map.of(
            "AAPL", 230.0, "MSFT", 420.0, "GOOGL", 170.0, "AMZN", 200.0, "META", 580.0,
            "NVDA", 140.0, "AMD", 140.0, "INTC", 22.0, "TSM", 190.0);
    /** Sensibilité au facteur sectoriel IA (INTC plus faible). */
    private static final Map<String, Double> SECTOR_BETA = Map.of(
            "NVDA", 1.0, "AMD", 0.9, "TSM", 0.7, "INTC", 0.25);

    private final int ticksPerSecond;
    private final Random rnd;
    private final Map<String, Double> prices = new HashMap<>();
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "fake-source");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean running;
    private int next;

    public FakeSource(int ticksPerSecond, long seed) {
        if (ticksPerSecond <= 0) {
            throw new IllegalArgumentException("débit invalide");
        }
        this.ticksPerSecond = ticksPerSecond;
        this.rnd = new Random(seed);
        prices.putAll(START);
    }

    @Override
    public void start(Consumer<Tick> sink) {
        LOG.warning("=== SOURCE FAKE ACTIVE : données ALÉATOIRES, réservé aux tests locaux ===");
        running = true;
        // Un « pas » de marché tous les 100 ms ; chaque pas émet ticksPerSecond/10 ticks.
        int perStep = Math.max(1, ticksPerSecond / 10);
        long periodMicros = ticksPerSecond >= 10 ? 100_000 : 1_000_000L / ticksPerSecond;
        exec.scheduleAtFixedRate(() -> step(sink, perStep), 0, periodMicros, TimeUnit.MICROSECONDS);
    }

    /** Un pas de simulation (package-private pour les tests). */
    synchronized void step(Consumer<Tick> sink, int count) {
        double market = rnd.nextGaussian() * 0.0004;
        double tech = rnd.nextGaussian() * 0.0003;
        double ai = rnd.nextGaussian() * 0.0008;
        for (String s : Symbols.ALL) {
            double sector = Symbols.TECH.contains(s) ? tech : ai * SECTOR_BETA.get(s);
            double r = market + sector + rnd.nextGaussian() * 0.0003;
            prices.put(s, prices.get(s) * Math.exp(r));
        }
        long now = System.currentTimeMillis();
        for (int i = 0; i < count; i++) {
            String s = Symbols.ALL.get(next);
            next = (next + 1) % Symbols.ALL.size();
            double p = Math.round(prices.get(s) * 100.0) / 100.0;
            sink.accept(new Tick(s, p, 1 + rnd.nextInt(500), now, 0, SOURCE));
        }
    }

    @Override
    public boolean isConnected() {
        return running;
    }

    @Override
    public String name() {
        return SOURCE;
    }

    @Override
    public void close() {
        running = false;
        exec.shutdownNow();
    }
}
