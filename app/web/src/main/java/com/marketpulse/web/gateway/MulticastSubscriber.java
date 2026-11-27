package com.marketpulse.web.gateway;

import com.marketpulse.common.codec.TickCodec;
import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Heartbeat;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.net.HeartbeatMonitor;
import com.marketpulse.common.net.MulticastListener;
import com.marketpulse.common.net.SequenceTracker;
import com.marketpulse.common.util.Logs;

import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Abonné multicast de vm-web : ticks (239.1.1.1:5000) et heartbeats (239.1.1.2:5001).
 * Vérifie les numéros de séquence (pertes loggées) et surveille le collecteur (hors ligne après 6 s).
 */
public class MulticastSubscriber implements AutoCloseable {

    private static final Logger LOG = Logs.get(MulticastSubscriber.class);

    private final SequenceTracker sequence = new SequenceTracker();
    private final HeartbeatMonitor heartbeats;
    private final Consumer<Tick> onTick;
    private final Consumer<Boolean> onCollectorState;
    private final MulticastListener tickListener;
    private final MulticastListener hbListener;
    private final ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "hb-watch");
        t.setDaemon(true);
        return t;
    });
    private long gapsSinceLastLog;
    private long lastGapLogAt;

    public MulticastSubscriber(Consumer<Tick> onTick, Consumer<Boolean> onCollectorState) {
        this.onTick = onTick;
        this.onCollectorState = onCollectorState;
        this.heartbeats = new HeartbeatMonitor(NetConfig.heartbeatTimeoutMs());
        this.tickListener = new MulticastListener("ticks", NetConfig.tickGroup(), NetConfig.tickPort(), this::onTickFrame);
        this.hbListener = new MulticastListener("heartbeats", NetConfig.heartbeatGroup(), NetConfig.heartbeatPort(),
                this::onHeartbeatFrame);
    }

    public void start() throws IOException {
        tickListener.start();
        hbListener.start();
        watcher.scheduleAtFixedRate(this::checkCollector, 250, 250, TimeUnit.MILLISECONDS);
    }

    void onTickFrame(String frame) {
        Tick t = TickCodec.decode(frame);
        SequenceTracker.Outcome o = sequence.onSequence(t.seq());
        if (o == SequenceTracker.Outcome.GAP) {
            logGap(t.seq());
        } else if (o == SequenceTracker.Outcome.RESET) {
            LOG.info("Séquence réinitialisée à " + t.seq() + " (redémarrage du collecteur)");
        }
        onTick.accept(t);
    }

    private synchronized void logGap(long seq) {
        gapsSinceLastLog += sequence.lastGap();
        long now = System.currentTimeMillis();
        if (now - lastGapLogAt >= 1000) { // au plus un message par seconde
            LOG.warning("Paquets UDP perdus : " + gapsSinceLastLog + " (séquence reçue " + seq + ", total perdus "
                    + sequence.lost() + ", taux " + String.format("%.3f", sequence.lossRatePct()) + " %)");
            gapsSinceLastLog = 0;
            lastGapLogAt = now;
        }
    }

    void onHeartbeatFrame(String frame) {
        Heartbeat hb = TickCodec.decodeHeartbeat(frame);
        heartbeats.onHeartbeat(hb);
    }

    private void checkCollector() {
        Boolean change = heartbeats.pollTransition();
        if (change == null) {
            return;
        }
        if (change) {
            LOG.info("Collecteur EN LIGNE (heartbeat reçu)");
        } else {
            LOG.warning("Collecteur HORS LIGNE : aucun heartbeat depuis " + heartbeats.millisSinceLast() + " ms");
        }
        onCollectorState.accept(change);
    }

    public SequenceTracker sequence() {
        return sequence;
    }

    public HeartbeatMonitor heartbeats() {
        return heartbeats;
    }

    @Override
    public void close() {
        watcher.shutdownNow();
        tickListener.close();
        hbListener.close();
    }
}
