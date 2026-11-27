package com.marketpulse.common.model;

import java.io.Serializable;

/**
 * Un trade reçu de la source (Finnhub) puis diffusé en multicast.
 *
 * @param symbol    symbole (ex. NVDA)
 * @param price     prix du trade
 * @param volume    volume du trade
 * @param timestamp horodatage du trade en millisecondes (epoch)
 * @param seq       numéro de séquence attribué par le collecteur (0 tant que non publié)
 * @param source    origine de la donnée (FINNHUB, ou FAKE pour les tests locaux)
 */
public record Tick(String symbol, double price, long volume, long timestamp, long seq, String source)
        implements Serializable {

    /** Copie du tick avec un numéro de séquence. */
    public Tick withSeq(long newSeq) {
        return new Tick(symbol, price, volume, timestamp, newSeq, source);
    }
}
