package com.marketpulse.collector.source;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.util.Logs;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Source unique de MarketPulse : WebSocket Finnhub via {@code java.net.http.WebSocket} (JDK 17, aucune
 * librairie externe). Abonnement aux 9 symboles, reconnexion automatique avec back-off exponentiel
 * (1 s, 2 s, 4 s ... 60 s) et chien de garde si plus aucun message (même ping) n'arrive.
 *
 * <p>La clé API n'apparaît jamais dans les logs.</p>
 */
public class FinnhubSource implements TickSource {

    private static final Logger LOG = Logs.get(FinnhubSource.class);
    private static final long MAX_BACKOFF_MS = 60_000;
    /** Finnhub envoie des pings réguliers : 90 s de silence total = connexion morte. */
    private static final long WATCHDOG_SILENCE_MS = 90_000;

    private final String apiKey;
    private final String baseUrl;
    private final HttpClient http;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "finnhub-reconnect");
        t.setDaemon(true);
        return t;
    });

    private volatile Consumer<Tick> sink;
    private volatile WebSocket ws;
    private volatile boolean connected;
    private volatile boolean closed;
    private volatile long lastMessageAt;
    private long backoffMs = 1000;
    private final AtomicLong trades = new AtomicLong();

    public FinnhubSource(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("Clé Finnhub absente : définir FINNHUB_API_KEY");
        }
        this.apiKey = apiKey.trim();
        this.baseUrl = NetConfig.finnhubWsUrl();
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    @Override
    public void start(Consumer<Tick> sink) {
        this.sink = sink;
        connect();
        scheduler.scheduleAtFixedRate(this::watchdog, 30, 30, TimeUnit.SECONDS);
    }

    private void connect() {
        if (closed) {
            return;
        }
        URI uri = URI.create(baseUrl + "?token=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8));
        LOG.info(() -> "Connexion à " + baseUrl + " (token masqué)...");
        http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(uri, new Listener())
                .whenComplete((socket, err) -> {
                    if (err != null) {
                        String m = rootMessage(err);
                        LOG.warning("Échec de connexion Finnhub : " + m
                                + (m.contains("401") ? " (clé FINNHUB_API_KEY invalide ?)" : ""));
                        scheduleReconnect();
                    }
                });
    }

    private synchronized void scheduleReconnect() {
        connected = false;
        if (closed) {
            return;
        }
        long delay = backoffMs;
        backoffMs = Math.min(backoffMs * 2, MAX_BACKOFF_MS);
        LOG.info("Reconnexion Finnhub dans " + delay + " ms");
        scheduler.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
    }

    private void watchdog() {
        if (connected && System.currentTimeMillis() - lastMessageAt > WATCHDOG_SILENCE_MS) {
            LOG.warning("Aucun message Finnhub depuis " + WATCHDOG_SILENCE_MS / 1000 + " s : reconnexion forcée");
            WebSocket w = ws;
            if (w != null) {
                w.abort(); // onError/onClose ne sont pas garantis après abort : on relance nous-mêmes
            }
            scheduleReconnect();
        }
    }

    private static String rootMessage(Throwable t) {
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public String name() {
        return FinnhubMessageParser.SOURCE;
    }

    public long tradesReceived() {
        return trades.get();
    }

    @Override
    public void close() {
        closed = true;
        connected = false;
        WebSocket w = ws;
        if (w != null) {
            try {
                w.sendClose(WebSocket.NORMAL_CLOSURE, "arrêt").get(2, TimeUnit.SECONDS);
            } catch (Exception e) {
                w.abort();
            }
        }
        scheduler.shutdownNow();
    }

    /** Écouteur WebSocket : assemble les messages fragmentés puis les décode. */
    private final class Listener implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            ws = webSocket;
            lastMessageAt = System.currentTimeMillis();
            synchronized (FinnhubSource.this) {
                backoffMs = 1000;
            }
            CompletableFuture<WebSocket> chain = CompletableFuture.completedFuture(webSocket);
            for (String s : Symbols.ALL) {
                String msg = FinnhubMessageParser.subscribeMessage(s);
                chain = chain.thenCompose(w -> w.sendText(msg, true));
            }
            chain.whenComplete((w, err) -> {
                if (err != null) {
                    LOG.warning("Échec d'abonnement : " + rootMessage(err));
                    webSocket.abort();
                    scheduleReconnect();
                } else {
                    connected = true;
                    LOG.info("Connecté à Finnhub, abonné à " + Symbols.ALL.size() + " symboles " + Symbols.ALL);
                }
            });
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String msg = buffer.toString();
                buffer.setLength(0);
                lastMessageAt = System.currentTimeMillis();
                handle(msg);
            }
            webSocket.request(1);
            return null;
        }

        private void handle(String msg) {
            FinnhubMessageParser.Parsed p = FinnhubMessageParser.parse(msg);
            switch (p.type()) {
                case "trade" -> {
                    Consumer<Tick> s = sink;
                    for (Tick t : p.ticks()) {
                        trades.incrementAndGet();
                        if (s != null) {
                            s.accept(t);
                        }
                    }
                }
                case "ping" -> { /* ignoré, cf. CLAUDE.md */ }
                case "error" -> LOG.warning("Finnhub signale une erreur : " + p.error());
                default -> LOG.fine(() -> "Message Finnhub ignoré : " + p.type());
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            LOG.warning("WebSocket Finnhub fermée (" + statusCode + " " + reason + ")");
            scheduleReconnect();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            LOG.log(Level.WARNING, "Erreur WebSocket Finnhub : " + rootMessage(error));
            scheduleReconnect();
        }
    }
}
