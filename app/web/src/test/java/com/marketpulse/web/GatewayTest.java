package com.marketpulse.web;

import com.marketpulse.collector.net.HeartbeatEmitter;
import com.marketpulse.collector.net.MulticastPublisher;
import com.marketpulse.common.model.Tick;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Tâche 3 : multicast -> Web Gateway -> /api/history et WebSocket navigateur. */
class GatewayTest {

    @BeforeAll
    static void config() {
        System.setProperty("MP_MCAST_TTL", "0");
        System.setProperty("MP_TICK_GROUP", "239.255.72.1");
        System.setProperty("MP_TICK_PORT", "47201");
        System.setProperty("MP_HB_GROUP", "239.255.72.2");
        System.setProperty("MP_HB_PORT", "47202");
        System.setProperty("MP_WEB_AUTH", "off"); // la page de login est testée dans le test d'intégration
        System.setProperty("MP_COMPUTE_HOST", "127.0.0.1");
        System.setProperty("MP_RMI_REGISTRY_PORT", "1");     // pas de vm-compute dans ce test
        System.setProperty("MP_JMS_URL", "tcp://127.0.0.1:1");
    }

    @AfterAll
    static void clean() {
        for (String k : List.of("MP_MCAST_TTL", "MP_TICK_GROUP", "MP_TICK_PORT", "MP_HB_GROUP", "MP_HB_PORT",
                "MP_WEB_AUTH", "MP_COMPUTE_HOST", "MP_RMI_REGISTRY_PORT", "MP_JMS_URL")) {
            System.clearProperty(k);
        }
    }

    @Test
    void ticksReachBrowserAndCollectorStatusIsTracked() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        try (WebApp web = new WebApp().start("127.0.0.1", 0);
             MulticastPublisher pub = new MulticastPublisher("239.255.72.1", 47201);
             HeartbeatEmitter hb = new HeartbeatEmitter("239.255.72.2", 47202, 200, "collector-test", () -> true)) {

            List<String> wsMessages = new CopyOnWriteArrayList<>();
            WebSocket ws = http.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://127.0.0.1:" + web.port() + "/ws"), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                            wsMessages.add(data.toString());
                            w.request(1);
                            return null;
                        }
                    }).get(5, TimeUnit.SECONDS);

            hb.start();
            for (int i = 0; i < 20; i++) {
                pub.publish(new Tick("NVDA", 140 + i * 0.1, 5, System.currentTimeMillis(), 0, "FAKE"));
                pub.publish(new Tick("AMD", 120 + i * 0.1, 5, System.currentTimeMillis(), 0, "FAKE"));
                Thread.sleep(50);
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (wsMessages.stream().noneMatch(m -> m.contains("\"ticks\"") && m.contains("NVDA"))
                    && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertTrue(wsMessages.stream().anyMatch(m -> m.contains("\"ticks\"") && m.contains("NVDA")),
                    "ticks reçus en WebSocket");
            assertEquals(40, web.subscriber().sequence().received());
            assertEquals(0, web.subscriber().sequence().lost());
            assertTrue(web.subscriber().heartbeats().isOnline(), "collecteur en ligne");

            String history = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.port()
                    + "/api/history")).build(), HttpResponse.BodyHandlers.ofString()).body();
            assertTrue(history.contains("\"NVDA\":[["), history);

            String symbols = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.port()
                    + "/api/symbols")).build(), HttpResponse.BodyHandlers.ofString()).body();
            assertTrue(symbols.contains("TSM"));

            String index = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.port()
                    + "/")).build(), HttpResponse.BodyHandlers.ofString()).body();
            assertTrue(index.contains("chart.umd.min.js"));
            ws.abort();
        }
    }
}
