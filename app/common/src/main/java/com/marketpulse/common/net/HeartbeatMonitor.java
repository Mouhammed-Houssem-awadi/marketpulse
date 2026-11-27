package com.marketpulse.common.net;

import com.marketpulse.common.model.Heartbeat;

import java.util.function.LongSupplier;

/**
 * Détection de panne du collecteur : s'il n'y a eu aucun heartbeat depuis plus de {@code timeoutMs}
 * (6 s par défaut, soit 3 heartbeats manqués), le collecteur est déclaré hors ligne.
 * L'horloge est injectable pour les tests.
 */
public class HeartbeatMonitor {

    private final long timeoutMs;
    private final LongSupplier clock;
    private volatile long lastReceivedAt = -1;
    private volatile Heartbeat last;
    private volatile boolean reportedOnline;
    private final SequenceTracker sequence = new SequenceTracker();

    public HeartbeatMonitor(long timeoutMs) {
        this(timeoutMs, System::currentTimeMillis);
    }

    public HeartbeatMonitor(long timeoutMs, LongSupplier clock) {
        this.timeoutMs = timeoutMs;
        this.clock = clock;
    }

    public void onHeartbeat(Heartbeat hb) {
        last = hb;
        lastReceivedAt = clock.getAsLong();
        sequence.onSequence(hb.seq());
    }

    /** En ligne = au moins un heartbeat reçu et le dernier date de moins de timeoutMs. */
    public boolean isOnline() {
        long at = lastReceivedAt;
        return at >= 0 && clock.getAsLong() - at <= timeoutMs;
    }

    /** Ancienneté du dernier heartbeat en ms, -1 si jamais reçu. */
    public long millisSinceLast() {
        long at = lastReceivedAt;
        return at < 0 ? -1 : clock.getAsLong() - at;
    }

    public Heartbeat last() {
        return last;
    }

    public long timeoutMs() {
        return timeoutMs;
    }

    public long missedHeartbeats() {
        return sequence.lost();
    }

    /**
     * À appeler périodiquement : renvoie l'état s'il a changé depuis le dernier appel
     * (Boolean.TRUE = repassé en ligne, Boolean.FALSE = passé hors ligne), sinon null.
     */
    public synchronized Boolean pollTransition() {
        boolean online = isOnline();
        if (online != reportedOnline) {
            reportedOnline = online;
            return online;
        }
        return null;
    }
}
