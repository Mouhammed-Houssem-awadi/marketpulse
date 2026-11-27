package com.marketpulse.compute.db;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Alert;
import com.marketpulse.common.model.Condition;
import com.marketpulse.common.model.Order;
import com.marketpulse.common.model.OrderStatus;
import com.marketpulse.common.model.Side;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.util.Logs;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Écriture asynchrone dans PostgreSQL (historique des ticks, alertes, ordres simulés).
 * Le thread multicast et les appels RMI ne font que déposer dans une file ; un thread dédié écrit
 * par lots chaque seconde. Si la base est indisponible, les éléments sont abandonnés (comptés) et la
 * connexion est retentée : le flux temps réel ne dépend jamais de la base.
 *
 * <p>MP_DB_URL=none désactive complètement la base (tests locaux).</p>
 */
public class PgWriter implements AutoCloseable {

    private static final Logger LOG = Logs.get(PgWriter.class);
    private static final int QUEUE_CAPACITY = 100_000;
    private static final int BATCH_MAX = 5000;

    static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS ticks ("
            + " id BIGSERIAL PRIMARY KEY, symbol VARCHAR(10) NOT NULL, price NUMERIC(16,6) NOT NULL,"
            + " volume BIGINT NOT NULL, ts TIMESTAMPTZ NOT NULL, seq BIGINT NOT NULL, source VARCHAR(20) NOT NULL)",
        "CREATE INDEX IF NOT EXISTS ticks_symbol_ts ON ticks (symbol, ts)",
        "CREATE TABLE IF NOT EXISTS alerts ("
            + " id BIGINT PRIMARY KEY, symbol VARCHAR(10) NOT NULL, condition VARCHAR(5) NOT NULL,"
            + " threshold NUMERIC(16,6) NOT NULL, state VARCHAR(10) NOT NULL, trigger_price NUMERIC(16,6),"
            + " created_at TIMESTAMPTZ NOT NULL, triggered_at TIMESTAMPTZ)",
        "CREATE TABLE IF NOT EXISTS orders ("
            + " id BIGINT PRIMARY KEY, symbol VARCHAR(10) NOT NULL, side VARCHAR(4) NOT NULL,"
            + " quantity INT NOT NULL, status VARCHAR(10) NOT NULL, executed_price NUMERIC(16,6),"
            + " created_at TIMESTAMPTZ NOT NULL, executed_at TIMESTAMPTZ, message TEXT)"
    };

    private final String url;
    private final boolean enabled;
    private final BlockingQueue<Object> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private volatile boolean running;
    private Thread thread;
    private Connection conn;
    private long nextConnectAttempt;

    public PgWriter() {
        this(NetConfig.dbUrl());
    }

    public PgWriter(String url) {
        this.url = url;
        this.enabled = url != null && !"none".equalsIgnoreCase(url);
    }

    public boolean enabled() {
        return enabled;
    }

    public void start() {
        if (!enabled) {
            LOG.warning("PostgreSQL désactivé (MP_DB_URL=none) : aucun historique enregistré");
            return;
        }
        running = true;
        thread = new Thread(this::loop, "pg-writer");
        thread.setDaemon(true);
        thread.start();
    }

    // ------------------------------------------------------------------ dépôt (non bloquant)

    public void enqueue(Tick t) {
        offer(t);
    }

    public void save(Alert a) {
        offer(a);
    }

    public void save(Order o) {
        offer(o);
    }

    private void offer(Object o) {
        if (enabled && !queue.offer(o)) {
            long d = dropped.incrementAndGet();
            if (d == 1 || d % 10_000 == 0) {
                LOG.warning("File PostgreSQL pleine : " + d + " éléments abandonnés");
            }
        }
    }

    public long written() {
        return written.get();
    }

    public long dropped() {
        return dropped.get();
    }

    // ------------------------------------------------------------------ lecture au démarrage

    /** Plus grand id de la table alerts/orders (0 si vide ou base absente). */
    public long maxId(String table) {
        if (!enabled || !("alerts".equals(table) || "orders".equals(table))) {
            return 0;
        }
        try (Connection c = open(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(id), 0) FROM " + table)) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) {
            LOG.warning("Lecture de " + table + " impossible : " + e.getMessage());
            return 0;
        }
    }

    /** Alertes encore actives (rechargées au redémarrage de vm-compute). */
    public List<Alert> activeAlerts() {
        List<Alert> out = new ArrayList<>();
        if (!enabled) {
            return out;
        }
        try (Connection c = open(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, symbol, condition, threshold, created_at FROM alerts"
                     + " WHERE state = 'ACTIVE' ORDER BY id")) {
            while (rs.next()) {
                out.add(new Alert(rs.getLong(1), rs.getString(2), Condition.valueOf(rs.getString(3)),
                        rs.getDouble(4), true, Double.NaN, rs.getTimestamp(5).getTime(), 0, Alert.ACTIVE));
            }
        } catch (SQLException e) {
            LOG.warning("Chargement des alertes impossible : " + e.getMessage());
        }
        return out;
    }

    /** Derniers ordres (affichage après redémarrage). */
    public List<Order> recentOrders(int limit) {
        List<Order> out = new ArrayList<>();
        if (!enabled) {
            return out;
        }
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(
                "SELECT id, symbol, side, quantity, status, executed_price, created_at, executed_at, message"
                        + " FROM orders ORDER BY id DESC LIMIT ?")) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    double px = rs.getDouble(6);
                    if (rs.wasNull()) {
                        px = Double.NaN;
                    }
                    Timestamp ex = rs.getTimestamp(8);
                    out.add(new Order(rs.getLong(1), rs.getString(2), Side.valueOf(rs.getString(3)), rs.getInt(4),
                            OrderStatus.valueOf(rs.getString(5)), px, rs.getTimestamp(7).getTime(),
                            ex == null ? 0 : ex.getTime(), rs.getString(9)));
                }
            }
        } catch (SQLException e) {
            LOG.warning("Chargement des ordres impossible : " + e.getMessage());
        }
        return out;
    }

    // ------------------------------------------------------------------ thread d'écriture

    private Connection open() throws SQLException {
        Connection c = DriverManager.getConnection(url, NetConfig.dbUser(), NetConfig.dbPassword());
        try (Statement st = c.createStatement()) {
            for (String ddl : SCHEMA) {
                st.execute(ddl);
            }
        }
        return c;
    }

    private void loop() {
        List<Object> batch = new ArrayList<>(BATCH_MAX);
        while (running) {
            try {
                Object first = queue.poll(1, TimeUnit.SECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, BATCH_MAX - 1);
                write(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                batch.clear();
            }
        }
    }

    private void write(List<Object> batch) {
        if (conn == null) {
            if (System.currentTimeMillis() < nextConnectAttempt) {
                dropped.addAndGet(batch.size());
                return;
            }
            try {
                conn = open();
                LOG.info("Connecté à PostgreSQL " + url);
            } catch (SQLException e) {
                nextConnectAttempt = System.currentTimeMillis() + 10_000;
                dropped.addAndGet(batch.size());
                LOG.warning("PostgreSQL indisponible (" + e.getMessage() + "), nouvel essai dans 10 s");
                return;
            }
        }
        try (PreparedStatement ticks = conn.prepareStatement(
                "INSERT INTO ticks (symbol, price, volume, ts, seq, source) VALUES (?, ?, ?, ?, ?, ?)");
             PreparedStatement alerts = conn.prepareStatement(
                "INSERT INTO alerts (id, symbol, condition, threshold, state, trigger_price, created_at, triggered_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET state = EXCLUDED.state,"
                    + " trigger_price = EXCLUDED.trigger_price, triggered_at = EXCLUDED.triggered_at");
             PreparedStatement orders = conn.prepareStatement(
                "INSERT INTO orders (id, symbol, side, quantity, status, executed_price, created_at, executed_at, message)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET status = EXCLUDED.status,"
                    + " executed_price = EXCLUDED.executed_price, executed_at = EXCLUDED.executed_at,"
                    + " message = EXCLUDED.message")) {
            int nt = 0;
            for (Object o : batch) {
                if (o instanceof Tick t) {
                    ticks.setString(1, t.symbol());
                    ticks.setDouble(2, t.price());
                    ticks.setLong(3, t.volume());
                    ticks.setTimestamp(4, new Timestamp(t.timestamp()));
                    ticks.setLong(5, t.seq());
                    ticks.setString(6, t.source());
                    ticks.addBatch();
                    nt++;
                } else if (o instanceof Alert a) {
                    alerts.setLong(1, a.id());
                    alerts.setString(2, a.symbol());
                    alerts.setString(3, a.condition().name());
                    alerts.setDouble(4, a.threshold());
                    alerts.setString(5, a.state());
                    setNullableDouble(alerts, 6, a.triggerPrice());
                    alerts.setTimestamp(7, new Timestamp(a.createdAt()));
                    alerts.setTimestamp(8, a.triggeredAt() == 0 ? null : new Timestamp(a.triggeredAt()));
                    alerts.executeUpdate();
                } else if (o instanceof Order od) {
                    orders.setLong(1, od.id());
                    orders.setString(2, od.symbol());
                    orders.setString(3, od.side().name());
                    orders.setInt(4, od.quantity());
                    orders.setString(5, od.status().name());
                    setNullableDouble(orders, 6, od.executedPrice());
                    orders.setTimestamp(7, new Timestamp(od.createdAt()));
                    orders.setTimestamp(8, od.executedAt() == 0 ? null : new Timestamp(od.executedAt()));
                    orders.setString(9, od.message());
                    orders.executeUpdate();
                }
            }
            if (nt > 0) {
                ticks.executeBatch();
            }
            written.addAndGet(batch.size());
        } catch (SQLException e) {
            dropped.addAndGet(batch.size());
            LOG.warning("Écriture PostgreSQL échouée (" + e.getMessage() + "), reconnexion");
            try {
                conn.close();
            } catch (SQLException ignored) {
                // déjà cassée
            }
            conn = null;
        }
    }

    private static void setNullableDouble(PreparedStatement ps, int idx, double v) throws SQLException {
        if (Double.isNaN(v)) {
            ps.setNull(idx, Types.NUMERIC);
        } else {
            ps.setDouble(idx, v);
        }
    }

    @Override
    public void close() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // arrêt
            }
        }
    }
}
