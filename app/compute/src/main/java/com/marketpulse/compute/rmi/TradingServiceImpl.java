package com.marketpulse.compute.rmi;

import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.model.Alert;
import com.marketpulse.common.model.Condition;
import com.marketpulse.common.model.Order;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.rmi.TradingService;
import com.marketpulse.common.util.Logs;
import com.marketpulse.compute.db.PgWriter;
import com.marketpulse.compute.jms.AlertPublisher;
import com.marketpulse.compute.jms.OrderWorker;
import com.marketpulse.compute.store.TickStore;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Alertes de prix et ordres SIMULÉS. Aucun vrai trading : un ordre est « exécuté » au dernier prix
 * reçu en multicast, par le worker de la queue JMS orders.pending.
 */
public class TradingServiceImpl implements TradingService {

    private static final Logger LOG = Logs.get(TradingServiceImpl.class);
    public static final int MAX_QUANTITY = 1_000_000;
    private static final int ORDERS_IN_MEMORY = 1000;

    private final TickStore store;
    private final PgWriter pg;
    private AlertPublisher alertPublisher;
    private OrderWorker orderWorker;
    private final Map<Long, Alert> alerts = new ConcurrentHashMap<>();
    private final ConcurrentSkipListMap<Long, Order> orders = new ConcurrentSkipListMap<>();
    private final AtomicLong alertIds = new AtomicLong();
    private final AtomicLong orderIds = new AtomicLong();

    public TradingServiceImpl(TickStore store, PgWriter pg) {
        this.store = store;
        this.pg = pg;
    }

    /** Branchement JMS (séparé du constructeur : le worker a besoin de {@link #processOrder}). */
    public void wire(AlertPublisher publisher, OrderWorker worker) {
        this.alertPublisher = publisher;
        this.orderWorker = worker;
    }

    /** Reprise après redémarrage : ids et alertes actives relus en base. */
    public void restore() {
        alertIds.set(pg.maxId("alerts"));
        orderIds.set(pg.maxId("orders"));
        for (Alert a : pg.activeAlerts()) {
            alerts.put(a.id(), a);
        }
        for (Order o : pg.recentOrders(100)) {
            orders.put(o.id(), o);
        }
        if (!alerts.isEmpty() || !orders.isEmpty()) {
            LOG.info(alerts.size() + " alertes actives et " + orders.size() + " ordres rechargés depuis PostgreSQL");
        }
    }

    // ------------------------------------------------------------------ alertes

    @Override
    public long createAlert(String symbol, Condition c, double threshold) {
        Symbols.require(symbol);
        if (c == null) {
            throw new IllegalArgumentException("Condition obligatoire (ABOVE ou BELOW)");
        }
        if (!Double.isFinite(threshold) || threshold <= 0) {
            throw new IllegalArgumentException("Seuil invalide : " + threshold);
        }
        Alert a = Alert.create(alertIds.incrementAndGet(), symbol, c, threshold);
        alerts.put(a.id(), a);
        pg.save(a);
        LOG.info("Alerte #" + a.id() + " créée : " + symbol + " " + c + " " + threshold);
        return a.id();
    }

    @Override
    public void cancelAlert(long alertId) {
        Alert a = alerts.get(alertId);
        if (a == null) {
            throw new IllegalArgumentException("Alerte inconnue : " + alertId);
        }
        Alert cancelled = alerts.computeIfPresent(alertId, (id, cur) -> cur.active() ? cur.cancelled() : cur);
        if (cancelled != null && Alert.CANCELLED.equals(cancelled.state())) {
            pg.save(cancelled);
            LOG.info("Alerte #" + alertId + " annulée");
        }
    }

    /** Appelé pour chaque tick reçu en multicast : déclenche les alertes atteintes (une seule fois chacune). */
    public void onTick(Tick t) {
        for (Alert a : alerts.values()) {
            if (a.active() && a.symbol().equals(t.symbol()) && a.condition().isMet(t.price(), a.threshold())) {
                Alert triggered = a.triggered(t.price(), System.currentTimeMillis());
                if (alerts.replace(a.id(), a, triggered)) { // évite un double déclenchement concurrent
                    pg.save(triggered);
                    if (alertPublisher != null) {
                        alertPublisher.publish(triggered);
                    }
                }
            }
        }
    }

    @Override
    public List<Alert> listAlerts() {
        return alerts.values().stream().sorted(Comparator.comparingLong(Alert::id).reversed()).limit(200).toList();
    }

    // ------------------------------------------------------------------ ordres simulés

    @Override
    public long placeOrder(Order req) {
        if (req == null) {
            throw new IllegalArgumentException("Ordre absent");
        }
        Symbols.require(req.symbol());
        if (req.side() == null) {
            throw new IllegalArgumentException("Sens obligatoire (BUY ou SELL)");
        }
        if (req.quantity() <= 0 || req.quantity() > MAX_QUANTITY) {
            throw new IllegalArgumentException("Quantité invalide : " + req.quantity());
        }
        long id = orderIds.incrementAndGet();
        Order o = Order.request(req.symbol(), req.side(), req.quantity()).withId(id);
        orders.put(id, o);
        trim();
        pg.save(o);
        try {
            if (orderWorker == null) {
                throw new javax.jms.JMSException("worker absent");
            }
            orderWorker.submit(o);
            LOG.info("Ordre simulé #" + id + " déposé dans la queue : " + o.side() + " " + o.quantity() + " " + o.symbol());
        } catch (javax.jms.JMSException e) {
            Order rejected = o.rejected("broker JMS indisponible", System.currentTimeMillis());
            orders.put(id, rejected);
            pg.save(rejected);
            LOG.warning("Ordre #" + id + " rejeté : " + e.getMessage());
        }
        return id;
    }

    /** Exécution simulée par le worker JMS, au dernier prix connu. */
    public void processOrder(long id) {
        Order o = orders.get(id);
        if (o == null) {
            LOG.warning("Ordre #" + id + " inconnu (ignoré)");
            return;
        }
        if (o.status() != com.marketpulse.common.model.OrderStatus.PENDING) {
            return; // déjà traité
        }
        Tick last = store.last(o.symbol());
        Order done = last == null
                ? o.rejected("aucun prix connu pour " + o.symbol(), System.currentTimeMillis())
                : o.executed(last.price(), System.currentTimeMillis());
        orders.put(id, done);
        pg.save(done);
        LOG.info("Ordre simulé #" + id + " " + done.status() + (last == null ? "" : " à " + last.price()));
    }

    @Override
    public List<Order> listOrders(int limit) {
        int n = Math.max(1, Math.min(limit, 500));
        return orders.descendingMap().values().stream().limit(n).toList();
    }

    private void trim() {
        while (orders.size() > ORDERS_IN_MEMORY) {
            orders.pollFirstEntry();
        }
    }
}
