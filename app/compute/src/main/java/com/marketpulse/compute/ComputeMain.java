package com.marketpulse.compute;

import com.marketpulse.common.util.Logs;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** Point d'entrée de vm-compute : abonné multicast, TickStore, PostgreSQL, RMI, JMS. */
public final class ComputeMain {

    private static final Logger LOG = Logs.get(ComputeMain.class);

    private ComputeMain() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");
        Logs.setup();
        ComputeServer server = new TradingComputeServer().start();
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            stop.countDown();
        }, "shutdown"));
        ScheduledExecutorService stats = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "stats");
            t.setDaemon(true);
            return t;
        });
        stats.scheduleAtFixedRate(() -> LOG.info(String.format(
                "Ticks reçus %d | perdus %d (%.3f %%) | écrits en base %d | abandonnés base %d",
                server.sequence().received(), server.sequence().lost(), server.sequence().lossRatePct(),
                server.pg().written(), server.pg().dropped())), 60, 60, TimeUnit.SECONDS);
        stop.await();
    }
}
