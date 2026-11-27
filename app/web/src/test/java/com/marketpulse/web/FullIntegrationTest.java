package com.marketpulse.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketpulse.collector.net.HeartbeatEmitter;
import com.marketpulse.collector.net.MulticastPublisher;
import com.marketpulse.collector.source.FakeSource;
import com.marketpulse.compute.TradingComputeServer;
import com.marketpulse.compute.db.PgWriter;
import com.marketpulse.compute.jms.JmsConnection;
import org.apache.activemq.broker.BrokerService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Test d'intégration LOCAL de toute la chaîne, sur une seule machine :
 * collecteur FAKE -> UDP multicast -> vm-compute (TickStore, RMI, JMS sur un vrai broker TCP) et
 * vm-web (gateway, login, API, WebSocket). Vérifie : abonnés, appels RMI, alerte JMS, ordre simulé,
 * panne de vm-compute (le flux continue) et panne du collecteur (détectée en 6 s par heartbeat).
 */
class FullIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> PROPS = List.of("MP_MCAST_TTL", "MP_TICK_GROUP", "MP_TICK_PORT", "MP_HB_GROUP",
            "MP_HB_PORT", "MP_COMPUTE_HOST", "MP_RMI_REGISTRY_PORT", "MP_RMI_OBJECT_PORT", "MP_JMS_URL", "MP_DB_URL",
            "MP_ADMIN_USER", "MP_ADMIN_PASSWORD", "MP_COOKIE_SECURE");
    private static int jmsPort;

    static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    @BeforeAll
    static void config() throws IOException {
        jmsPort = freePort();
        System.setProperty("MP_MCAST_TTL", "0");
        System.setProperty("MP_TICK_GROUP", "239.255.74.1");
        System.setProperty("MP_TICK_PORT", "47401");
        System.setProperty("MP_HB_GROUP", "239.255.74.2");
        System.setProperty("MP_HB_PORT", "47402");
        System.setProperty("MP_COMPUTE_HOST", "127.0.0.1");
        System.setProperty("java.rmi.server.hostname", "127.0.0.1");
        System.setProperty("MP_RMI_REGISTRY_PORT", String.valueOf(freePort()));
        System.setProperty("MP_RMI_OBJECT_PORT", String.valueOf(freePort()));
        System.setProperty("MP_JMS_URL", "failover:(tcp://127.0.0.1:" + jmsPort + ")?timeout=3000&maxReconnectDelay=2000");
        System.setProperty("MP_DB_URL", "none");
        System.setProperty("MP_ADMIN_USER", "admin");
        System.setProperty("MP_ADMIN_PASSWORD", "test-only-password");
        System.setProperty("MP_COOKIE_SECURE", "false");
    }

    @AfterAll
    static void clean() {
        PROPS.forEach(System::clearProperty);
    }

    private static void waitFor(String what, BooleanSupplier cond, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!cond.getAsBoolean() && System.currentTimeMillis() < end) {
            Thread.sleep(50);
        }
        assertTrue(cond.getAsBoolean(), what + " : non atteint en " + ms + " ms");
    }

    @Test
    void wholeChain() throws Exception {
        BrokerService broker = new BrokerService();
        broker.setPersistent(false);
        broker.setUseJmx(false);
        broker.addConnector("tcp://127.0.0.1:" + jmsPort);
        broker.start();

        TradingComputeServer compute = new TradingComputeServer(new PgWriter("none"), new JmsConnection());
        compute.start();
        WebApp web = new WebApp().start("127.0.0.1", 0);
        String base = "http://127.0.0.1:" + web.port();

        // ---- collecteur FAKE (même assemblage que CollectorMain --source=fake)
        FakeSource source = new FakeSource(90, 42);
        MulticastPublisher pub = new MulticastPublisher();
        HeartbeatEmitter hb = new HeartbeatEmitter("collector-fake", source::isConnected);
        hb.start();
        source.start(pub::publish);

        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = HttpClient.newBuilder().cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        try {
            // ---- 1. login obligatoire
            assertEquals(401, get(http, base + "/api/status").statusCode());
            assertEquals(302, get(http, base + "/").statusCode());
            assertEquals(401, login(http, base, "admin", "mauvais").statusCode());
            HttpResponse<String> ok = login(http, base, "admin", "test-only-password");
            assertEquals(302, ok.statusCode());
            assertEquals(200, get(http, base + "/").statusCode());

            // ---- 2. les deux abonnés multicast reçoivent le flux
            waitFor("ticks reçus par vm-compute", () -> compute.sequence().received() > 50, 10_000);
            waitFor("ticks reçus par vm-web", () -> web.subscriber().sequence().received() > 50, 10_000);
            JsonNode status = json(get(http, base + "/api/status"));
            assertTrue(status.at("/collector/online").asBoolean(), "collecteur en ligne");
            assertEquals(0, status.at("/flow/lost").asLong(), "aucune perte en local");

            // ---- 3. WebSocket authentifiée : prix poussés au navigateur
            List<String> ws = new CopyOnWriteArrayList<>();
            String cookieHeader = cookies.getCookieStore().getCookies().stream()
                    .map(c -> c.getName() + "=" + c.getValue()).reduce((a, b) -> a + "; " + b).orElseThrow();
            WebSocket socket = HttpClient.newHttpClient().newWebSocketBuilder().header("Cookie", cookieHeader)
                    .buildAsync(URI.create("ws://127.0.0.1:" + web.port() + "/ws"), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onText(WebSocket w, CharSequence d, boolean last) {
                            ws.add(d.toString());
                            w.request(1);
                            return null;
                        }
                    }).get(5, TimeUnit.SECONDS);
            waitFor("ticks en WebSocket", () -> ws.stream().anyMatch(m -> m.startsWith("{\"type\":\"ticks\"")), 5000);

            // ---- 4. appels RMI via l'API
            waitFor("RMI disponible", () -> {
                try {
                    return get(http, base + "/api/analytics/sectors").statusCode() == 200;
                } catch (Exception e) {
                    return false;
                }
            }, 10_000);
            JsonNode sectors = json(get(http, base + "/api/analytics/sectors"));
            assertTrue(sectors.has("Tech") && sectors.has("IA"));
            JsonNode ind = json(get(http, base + "/api/analytics/indicators?symbol=NVDA&window=5"));
            assertTrue(ind.get("movingAverage").asDouble() > 0, ind.toString());
            assertEquals(200, get(http, base + "/api/analytics/correlation?a=NVDA&b=AMD&window=10").statusCode());
            assertEquals(200, get(http, base + "/api/analytics/movers?n=3").statusCode());
            assertEquals(400, get(http, base + "/api/analytics/indicators?symbol=BTC&window=5").statusCode());

            // ---- 5. alerte : seuil franchi immédiatement -> JMS topic -> WebSocket
            double nvda = json(get(http, base + "/api/analytics/prices")).get("NVDA").asDouble();
            HttpResponse<String> alert = post(http, base + "/api/alerts",
                    "{\"symbol\":\"NVDA\",\"condition\":\"BELOW\",\"threshold\":" + (nvda * 2) + "}");
            assertEquals(201, alert.statusCode(), alert.body());
            long alertId = json(alert).get("id").asLong();
            waitFor("alerte JMS reçue en WebSocket", () -> ws.stream()
                    .anyMatch(m -> m.startsWith("{\"type\":\"alert\"") && m.contains("\"id\":" + alertId)), 10_000);
            assertTrue(get(http, base + "/api/alerts").body().contains("TRIGGERED"));

            // ---- 6. ordre simulé : queue JMS -> worker -> EXECUTED
            HttpResponse<String> order = post(http, base + "/api/orders",
                    "{\"symbol\":\"AMD\",\"side\":\"BUY\",\"quantity\":10}");
            assertEquals(201, order.statusCode(), order.body());
            long orderId = json(order).get("id").asLong();
            waitFor("ordre exécuté", () -> {
                try {
                    for (JsonNode o : json(get(http, base + "/api/orders"))) {
                        if (o.get("id").asLong() == orderId) {
                            return "EXECUTED".equals(o.get("status").asText());
                        }
                    }
                    return false;
                } catch (Exception e) {
                    return false;
                }
            }, 10_000);

            // ---- 7. panne de vm-compute : 503 sur les calculs, mais le flux et le dashboard continuent
            compute.close();
            assertEquals(503, get(http, base + "/api/analytics/sectors").statusCode());
            long before = web.subscriber().sequence().received();
            Thread.sleep(1000);
            assertTrue(web.subscriber().sequence().received() > before, "le flux continue sans vm-compute");
            assertEquals(200, get(http, base + "/api/history").statusCode());

            // ---- 8. panne du collecteur (équivalent kill -9) : hors ligne détecté en ~6 s
            source.close();
            hb.close();
            long killedAt = System.currentTimeMillis();
            waitFor("collecteur déclaré hors ligne", () -> {
                try {
                    return !json(get(http, base + "/api/status")).at("/collector/online").asBoolean();
                } catch (Exception e) {
                    return false;
                }
            }, 9000);
            long detection = System.currentTimeMillis() - killedAt;
            System.out.println("Délai de détection de la panne du collecteur : " + detection + " ms");
            assertTrue(detection <= 6500, "détection en " + detection + " ms");
            waitFor("dashboard prévenu en WebSocket", () -> ws.stream()
                    .anyMatch(m -> m.contains("\"type\":\"collector\"") && m.contains("false")), 2000);
            socket.abort();
        } finally {
            source.close();
            hb.close();
            pub.close();
            web.close();
            compute.close();
            broker.stop();
        }
    }

    private static HttpResponse<String> get(HttpClient c, String url) throws IOException, InterruptedException {
        return c.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient c, String url, String body)
            throws IOException, InterruptedException {
        return c.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> login(HttpClient c, String base, String u, String p)
            throws IOException, InterruptedException {
        return c.send(HttpRequest.newBuilder(URI.create(base + "/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("username=" + u + "&password=" + p)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> r) throws IOException {
        return JSON.readTree(r.body());
    }
}
