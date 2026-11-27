package com.marketpulse.web.api;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Condition;
import com.marketpulse.common.model.Order;
import com.marketpulse.common.model.Side;
import com.marketpulse.common.rmi.MarketAnalytics;
import com.marketpulse.common.rmi.TradingService;
import com.marketpulse.common.util.Logs;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.RMISocketFactory;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Client RMI vers vm-compute (MarketAnalytics, TradingService) exposé au navigateur en JSON.
 * Les stubs sont recherchés à la demande ; en cas d'erreur réseau ils sont oubliés et la requête
 * suivante refait un lookup : le dashboard survit à un redémarrage de vm-compute.
 */
public class AnalyticsController implements AutoCloseable {

    private static final Logger LOG = Logs.get(AnalyticsController.class);

    private volatile MarketAnalytics analytics;
    private volatile TradingService trading;
    private volatile boolean available;
    private final ScheduledExecutorService probe = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "rmi-probe");
        t.setDaemon(true);
        return t;
    });

    @FunctionalInterface
    interface RemoteCall<S, T> {
        T call(S service) throws RemoteException;
    }

    public AnalyticsController() {
        installTimeouts();
        probe.scheduleWithFixedDelay(this::ping, 0, 5, TimeUnit.SECONDS);
    }

    private static void installTimeouts() {
        try {
            if (RMISocketFactory.getSocketFactory() == null) {
                RMISocketFactory.setSocketFactory(new TimeoutSocketFactory(NetConfig.rmiTimeoutMs()));
            }
        } catch (IOException e) {
            LOG.warning("Délais RMI non installés : " + e.getMessage());
        }
    }

    private synchronized void lookup() throws RemoteException {
        if (analytics != null && trading != null) {
            return;
        }
        Registry r = LocateRegistry.getRegistry(NetConfig.computeHost(), NetConfig.rmiRegistryPort());
        try {
            analytics = (MarketAnalytics) r.lookup(NetConfig.RMI_ANALYTICS);
            trading = (TradingService) r.lookup(NetConfig.RMI_TRADING);
        } catch (NotBoundException e) {
            throw new RemoteException("objet non enregistré : " + e.getMessage());
        }
    }

    private void lost(RemoteException e) {
        if (available) {
            LOG.warning("vm-compute injoignable (RMI) : " + e.getMessage());
        }
        available = false;
        analytics = null;
        trading = null;
    }

    private <T> T onAnalytics(RemoteCall<MarketAnalytics, T> c) {
        try {
            lookup();
            T out = c.call(analytics);
            markAvailable();
            return out;
        } catch (RemoteException e) {
            lost(e);
            throw new ServiceUnavailableException("Serveur de calcul (vm-compute) indisponible");
        }
    }

    private <T> T onTrading(RemoteCall<TradingService, T> c) {
        try {
            lookup();
            T out = c.call(trading);
            markAvailable();
            return out;
        } catch (RemoteException e) {
            lost(e);
            throw new ServiceUnavailableException("Serveur de trading (vm-compute) indisponible");
        }
    }

    private void markAvailable() {
        if (!available) {
            LOG.info("vm-compute joignable (RMI " + NetConfig.computeHost() + ":" + NetConfig.rmiRegistryPort() + ")");
        }
        available = true;
    }

    private void ping() {
        try {
            onAnalytics(MarketAnalytics::lastPrices);
        } catch (RuntimeException ignored) {
            // état déjà mis à jour
        }
    }

    public boolean available() {
        return available;
    }

    // ------------------------------------------------------------------ routes

    record AlertRequest(String symbol, String condition, Double threshold) {
    }

    record OrderRequest(String symbol, String side, Integer quantity) {
    }

    public void routes(Javalin app) {
        app.get("/api/analytics/correlation", ctx -> {
            String a = ctx.queryParam("a");
            String b = ctx.queryParam("b");
            int w = intParam(ctx, "window", 120);
            ctx.json(Map.of("a", a, "b", b, "window", w, "value", onAnalytics(s -> s.correlation(a, b, w))));
        });
        app.get("/api/analytics/sectors", ctx -> ctx.json(onAnalytics(MarketAnalytics::sectorPerformance)));
        app.get("/api/analytics/movers", ctx -> {
            int n = intParam(ctx, "n", 3);
            ctx.json(onAnalytics(s -> s.topMovers(n)));
        });
        app.get("/api/analytics/indicators", ctx -> {
            String sym = ctx.queryParam("symbol");
            int w = intParam(ctx, "window", 50);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("symbol", sym);
            out.put("window", w);
            out.put("movingAverage", onAnalytics(s -> s.movingAverage(sym, w)));
            out.put("volatility", onAnalytics(s -> s.volatility(sym, w)));
            ctx.json(out);
        });
        app.get("/api/analytics/prices", ctx -> ctx.json(onAnalytics(MarketAnalytics::lastPrices)));

        app.get("/api/alerts", ctx -> ctx.json(onTrading(TradingService::listAlerts)));
        app.post("/api/alerts", ctx -> {
            AlertRequest r = ctx.bodyAsClass(AlertRequest.class);
            if (r.threshold() == null || r.condition() == null) {
                throw new IllegalArgumentException("symbol, condition et threshold sont obligatoires");
            }
            Condition c = Condition.valueOf(r.condition().toUpperCase(Locale.ROOT));
            long id = onTrading(s -> s.createAlert(r.symbol(), c, r.threshold()));
            ctx.status(201).json(Map.of("id", id));
        });
        app.delete("/api/alerts/{id}", ctx -> {
            long id = Long.parseLong(ctx.pathParam("id"));
            onTrading(s -> {
                s.cancelAlert(id);
                return null;
            });
            ctx.status(204);
        });
        app.get("/api/orders", ctx -> ctx.json(onTrading(s -> s.listOrders(intParam(ctx, "limit", 50)))));
        app.post("/api/orders", ctx -> {
            OrderRequest r = ctx.bodyAsClass(OrderRequest.class);
            if (r.side() == null || r.quantity() == null) {
                throw new IllegalArgumentException("symbol, side et quantity sont obligatoires");
            }
            Order o = Order.request(r.symbol(), Side.valueOf(r.side().toUpperCase(Locale.ROOT)), r.quantity());
            long id = onTrading(s -> s.placeOrder(o));
            ctx.status(201).json(Map.of("id", id, "simulated", true));
        });
    }

    private static int intParam(Context ctx, String name, int def) {
        String v = ctx.queryParam(name);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Paramètre " + name + " invalide : " + v);
        }
    }

    @Override
    public void close() {
        probe.shutdownNow();
    }
}
