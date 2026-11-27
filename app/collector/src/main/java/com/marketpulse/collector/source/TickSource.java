package com.marketpulse.collector.source;

import com.marketpulse.common.model.Tick;

import java.util.function.Consumer;

/** Source de ticks. En production il n'y en a qu'une : Finnhub. */
public interface TickSource extends AutoCloseable {

    /** Démarre la source ; chaque tick reçu (sans numéro de séquence) est passé au consommateur. */
    void start(Consumer<Tick> sink);

    /** true si la source est connectée (WebSocket ouverte pour Finnhub). */
    boolean isConnected();

    /** Nom court de la source (FINNHUB, FAKE). */
    String name();

    @Override
    void close();
}
