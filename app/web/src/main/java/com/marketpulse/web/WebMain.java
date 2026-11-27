package com.marketpulse.web;

import com.marketpulse.common.util.Logs;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** Point d'entrée de vm-web : Web Gateway (abonné multicast) + dashboard Javalin. */
public final class WebMain {

    private static final Logger LOG = Logs.get(WebMain.class);

    private WebMain() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");
        Logs.setup();
        WebApp web = WebApp.startDefault();
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            web.close();
            stop.countDown();
        }, "shutdown"));
        ScheduledExecutorService stats = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "stats");
            t.setDaemon(true);
            return t;
        });
        stats.scheduleAtFixedRate(() -> {
            Map<String, Object> st = web.status();
            LOG.info("Statut " + st.get("collector") + " flux=" + st.get("flow") + " calcul=" + st.get("compute")
                    + " navigateurs=" + st.get("clients"));
        }, 60, 60, TimeUnit.SECONDS);
        stop.await();
    }
}
