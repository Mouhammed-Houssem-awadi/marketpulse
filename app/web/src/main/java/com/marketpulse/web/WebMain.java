package com.marketpulse.web;

import com.marketpulse.common.util.Logs;

import java.util.concurrent.CountDownLatch;

/** Point d'entrée de vm-web : Web Gateway (abonné multicast) + dashboard Javalin. */
public final class WebMain {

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
        stop.await();
    }
}
