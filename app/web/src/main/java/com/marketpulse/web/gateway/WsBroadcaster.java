package com.marketpulse.web.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.util.Logs;
import io.javalin.websocket.WsContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Diffuse les prix aux navigateurs en WebSocket. Les ticks sont « conflatés » : toutes les 500 ms on
 * envoie le dernier tick de chaque symbole (Finnhub peut envoyer des centaines de trades par seconde).
 * Tous les envois passent par un seul thread (les sessions Jetty ne sont pas faites pour des envois concurrents).
 */
public class WsBroadcaster implements AutoCloseable {

    private static final Logger LOG = Logs.get(WsBroadcaster.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Set<WsContext> clients = ConcurrentHashMap.newKeySet();
    private final Map<String, Tick> pending = new ConcurrentHashMap<>();
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ws-broadcast");
        t.setDaemon(true);
        return t;
    });

    /** statusSupplier : état périodique (collecteur, pertes...) envoyé toutes les secondes. */
    public WsBroadcaster(Supplier<Map<String, Object>> statusSupplier) {
        sender.scheduleAtFixedRate(this::flushTicks, 500, 500, TimeUnit.MILLISECONDS);
        sender.scheduleAtFixedRate(() -> sendNow(message("status", statusSupplier.get())), 1, 1, TimeUnit.SECONDS);
    }

    public void register(WsContext ctx) {
        clients.add(ctx);
    }

    public void unregister(WsContext ctx) {
        clients.remove(ctx);
    }

    public int clientCount() {
        return clients.size();
    }

    public void onTick(Tick t) {
        pending.put(t.symbol(), t);
    }

    /** Envoi immédiat (asynchrone) d'un événement : alerte déclenchée, changement d'état du collecteur... */
    public void publish(String type, Object data) {
        String msg = message(type, data);
        sender.execute(() -> sendNow(msg));
    }

    private void flushTicks() {
        if (pending.isEmpty()) {
            return;
        }
        List<Map<String, Object>> data = new ArrayList<>();
        for (String s : new ArrayList<>(pending.keySet())) {
            Tick t = pending.remove(s);
            if (t != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("s", t.symbol());
                m.put("p", t.price());
                m.put("v", t.volume());
                m.put("t", t.timestamp());
                m.put("seq", t.seq());
                data.add(m);
            }
        }
        sendNow(message("ticks", data));
    }

    private static String message(String type, Object data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("data", data);
        try {
            return JSON.writeValueAsString(m);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private void sendNow(String msg) {
        for (WsContext c : clients) {
            try {
                if (c.session.isOpen()) {
                    c.send(msg);
                } else {
                    clients.remove(c);
                }
            } catch (RuntimeException e) {
                LOG.fine(() -> "Client WebSocket retiré : " + e.getMessage());
                clients.remove(c);
            }
        }
    }

    @Override
    public void close() {
        sender.shutdownNow();
    }
}
