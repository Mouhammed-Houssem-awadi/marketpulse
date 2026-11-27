package com.marketpulse.compute;

import com.marketpulse.common.codec.TickCodec;
import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.net.MulticastListener;
import com.marketpulse.common.net.SequenceTracker;
import com.marketpulse.common.util.Logs;
import com.marketpulse.compute.db.PgWriter;
import com.marketpulse.compute.rmi.MarketAnalyticsImpl;
import com.marketpulse.compute.store.TickStore;

import java.io.IOException;
import java.rmi.NoSuchObjectException;
import java.rmi.Remote;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Assemble vm-compute : abonné multicast -> TickStore (+ PostgreSQL) et serveurs RMI.
 * Registry RMI sur 1099, objets exportés sur le port fixe 1100 (ouvert au pare-feu depuis vm-web seulement).
 */
public class ComputeServer implements AutoCloseable {

    private static final Logger LOG = Logs.get(ComputeServer.class);

    protected final TickStore store = new TickStore();
    protected final PgWriter pg;
    protected final MarketAnalyticsImpl analytics;
    private final SequenceTracker sequence = new SequenceTracker();
    private final List<Consumer<Tick>> tickListeners = new CopyOnWriteArrayList<>();
    private final List<Remote> exported = new CopyOnWriteArrayList<>();
    private MulticastListener listener;
    private Registry registry;
    private long lastGapLog;

    public ComputeServer() {
        this(new PgWriter());
    }

    public ComputeServer(PgWriter pg) {
        this.pg = pg;
        this.analytics = new MarketAnalyticsImpl(store);
    }

    public void addTickListener(Consumer<Tick> l) {
        tickListeners.add(l);
    }

    public ComputeServer start() throws IOException {
        pg.start();
        startServices();
        startRmi();
        listener = new MulticastListener("ticks", NetConfig.tickGroup(), NetConfig.tickPort(), this::onFrame);
        listener.start();
        return this;
    }

    /** Point d'extension (TradingService, JMS) appelé avant l'ouverture du registry. */
    protected void startServices() throws IOException {
    }

    /** Objets à publier dans le registry : nom -> objet. */
    protected void bindAll() throws IOException {
        bind(NetConfig.RMI_ANALYTICS, analytics);
    }

    private void startRmi() throws IOException {
        if (System.getProperty("java.rmi.server.hostname") == null) {
            // adresse que les stubs annoncent aux clients (sinon l'IP NAT peut être choisie)
            System.setProperty("java.rmi.server.hostname", NetConfig.computeHost());
        }
        registry = LocateRegistry.createRegistry(NetConfig.rmiRegistryPort());
        bindAll();
        LOG.info("Registry RMI sur le port " + NetConfig.rmiRegistryPort() + ", objets exportés sur "
                + NetConfig.rmiObjectPort() + " (hostname " + System.getProperty("java.rmi.server.hostname") + ")");
    }

    protected void bind(String name, Remote impl) throws IOException {
        Remote stub = UnicastRemoteObject.exportObject(impl, NetConfig.rmiObjectPort());
        exported.add(impl);
        registry.rebind(name, stub);
    }

    void onFrame(String frame) {
        Tick t = TickCodec.decode(frame);
        SequenceTracker.Outcome o = sequence.onSequence(t.seq());
        if (o == SequenceTracker.Outcome.GAP) {
            long now = System.currentTimeMillis();
            if (now - lastGapLog >= 1000) {
                lastGapLog = now;
                LOG.warning("Paquets UDP perdus : " + sequence.lastGap() + " avant la séquence " + t.seq()
                        + " (total " + sequence.lost() + ")");
            }
        } else if (o == SequenceTracker.Outcome.RESET) {
            LOG.info("Séquence réinitialisée à " + t.seq() + " (redémarrage du collecteur)");
        }
        if (store.add(t)) {
            pg.enqueue(t);
            for (Consumer<Tick> l : tickListeners) {
                l.accept(t);
            }
        }
    }

    public TickStore store() {
        return store;
    }

    public SequenceTracker sequence() {
        return sequence;
    }

    public PgWriter pg() {
        return pg;
    }

    /** Retire les objets du registry (simulation de panne dans les tests). */
    public void unexportAll() {
        for (Remote r : exported) {
            try {
                UnicastRemoteObject.unexportObject(r, true);
            } catch (NoSuchObjectException ignored) {
                // déjà retiré
            }
        }
        exported.clear();
        if (registry != null) {
            try {
                UnicastRemoteObject.unexportObject(registry, true);
            } catch (NoSuchObjectException ignored) {
                // déjà retiré
            }
            registry = null;
        }
    }

    @Override
    public void close() {
        if (listener != null) {
            listener.close();
        }
        unexportAll();
        pg.close();
    }
}
