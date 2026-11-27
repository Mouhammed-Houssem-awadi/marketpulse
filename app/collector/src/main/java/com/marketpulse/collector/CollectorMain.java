package com.marketpulse.collector;

import com.marketpulse.collector.net.HeartbeatEmitter;
import com.marketpulse.collector.net.MulticastPublisher;
import com.marketpulse.collector.source.FakeSource;
import com.marketpulse.collector.source.FinnhubSource;
import com.marketpulse.collector.source.TickSource;
import com.marketpulse.common.util.Logs;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Point d'entrée du collecteur (vm-collect).
 *
 * <pre>
 * java -jar collector.jar --source=finnhub          (production : FINNHUB_API_KEY obligatoire)
 * java -jar collector.jar --source=fake --rate=50   (TESTS LOCAUX UNIQUEMENT)
 * </pre>
 */
public final class CollectorMain {

    private static final Logger LOG = Logs.get(CollectorMain.class);

    /** Codes de sortie (systemd relance sur échec). */
    static final int EXIT_CONFIG = 2;

    private CollectorMain() {
    }

    /** Options de ligne de commande. */
    record Options(String source, int rate, long durationSec) {
        static Options parse(String[] args) {
            String source = "finnhub";
            int rate = 50;
            long duration = 0;
            for (String a : args) {
                if (a.startsWith("--source=")) {
                    source = a.substring("--source=".length()).toLowerCase();
                } else if (a.startsWith("--rate=")) {
                    rate = Integer.parseInt(a.substring("--rate=".length()));
                } else if (a.startsWith("--duration=")) {
                    duration = Long.parseLong(a.substring("--duration=".length()));
                } else {
                    throw new IllegalArgumentException("Option inconnue : " + a);
                }
            }
            if (!source.equals("finnhub") && !source.equals("fake")) {
                throw new IllegalArgumentException("--source doit valoir finnhub ou fake");
            }
            return new Options(source, rate, duration);
        }
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");
        Logs.setup();
        Options opt;
        try {
            opt = Options.parse(args);
        } catch (IllegalArgumentException e) {
            LOG.severe(e.getMessage());
            System.exit(EXIT_CONFIG);
            return;
        }

        TickSource source;
        if (opt.source().equals("fake")) {
            source = new FakeSource(opt.rate(), System.nanoTime());
        } else {
            String key = System.getenv("FINNHUB_API_KEY");
            if (key == null || key.isBlank()) {
                LOG.severe("FINNHUB_API_KEY absente : la mettre dans /etc/marketpulse/collector.env (droits 600)");
                System.exit(EXIT_CONFIG);
                return;
            }
            source = new FinnhubSource(key);
        }

        MulticastPublisher publisher = new MulticastPublisher();
        HeartbeatEmitter heartbeat = new HeartbeatEmitter("collector-" + source.name().toLowerCase(),
                source::isConnected);
        CountDownLatch stop = new CountDownLatch(1);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("Arrêt du collecteur (" + publisher.published() + " ticks publiés)");
            source.close();
            heartbeat.close();
            publisher.close();
            stop.countDown();
        }, "shutdown"));

        heartbeat.start();
        source.start(publisher::publish);

        ScheduledExecutorService stats = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "stats");
            t.setDaemon(true);
            return t;
        });
        long[] previous = {0};
        stats.scheduleAtFixedRate(() -> {
            long now = publisher.published();
            LOG.info(String.format("Source %s %s | %d ticks publiés (+%d/min) | %d erreurs d'envoi",
                    source.name(), source.isConnected() ? "connectée" : "DÉCONNECTÉE", now, now - previous[0],
                    publisher.errors()));
            previous[0] = now;
        }, 60, 60, TimeUnit.SECONDS);

        if (opt.durationSec() > 0) {
            stop.await(opt.durationSec(), TimeUnit.SECONDS);
            System.exit(0);
        }
        stop.await();
    }
}
