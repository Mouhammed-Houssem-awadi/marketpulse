package com.marketpulse.collector.net;

import com.marketpulse.common.codec.TickCodec;
import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Heartbeat;
import com.marketpulse.common.net.MulticastSender;
import com.marketpulse.common.util.Logs;

import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

/**
 * Émet un heartbeat toutes les 2 s sur 239.1.1.2:5001. Les abonnés déclarent le collecteur hors ligne
 * après 6 s de silence (3 heartbeats manqués).
 */
public class HeartbeatEmitter implements AutoCloseable {

    private static final Logger LOG = Logs.get(HeartbeatEmitter.class);

    private final MulticastSender sender;
    private final String sourceId;
    private final BooleanSupplier connected;
    private final long intervalMs;
    private final AtomicLong seq = new AtomicLong();
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "heartbeat");
        t.setDaemon(true);
        return t;
    });

    public HeartbeatEmitter(String sourceId, BooleanSupplier connected) throws IOException {
        this(NetConfig.heartbeatGroup(), NetConfig.heartbeatPort(), NetConfig.heartbeatIntervalMs(),
                sourceId, connected);
    }

    public HeartbeatEmitter(String group, int port, long intervalMs, String sourceId, BooleanSupplier connected)
            throws IOException {
        this.sender = new MulticastSender(group, port);
        this.sourceId = sourceId;
        this.connected = connected;
        this.intervalMs = intervalMs;
    }

    public void start() {
        exec.scheduleAtFixedRate(this::beat, 0, intervalMs, TimeUnit.MILLISECONDS);
        LOG.info("Heartbeats sur " + sender.describe() + " toutes les " + intervalMs + " ms");
    }

    void beat() {
        try {
            Heartbeat hb = new Heartbeat(sourceId, System.currentTimeMillis(), seq.incrementAndGet(),
                    connected.getAsBoolean());
            sender.send(TickCodec.encodeHeartbeatBytes(hb));
        } catch (IOException | RuntimeException e) {
            LOG.warning("Échec d'envoi du heartbeat : " + e.getMessage());
        }
    }

    public long sent() {
        return seq.get();
    }

    @Override
    public void close() {
        exec.shutdownNow();
        sender.close();
    }
}
