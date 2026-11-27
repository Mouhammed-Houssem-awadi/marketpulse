package com.marketpulse.common.model;

import java.io.Serializable;

/**
 * Alerte de prix.
 *
 * @param id           identifiant
 * @param symbol       symbole surveillé
 * @param condition    ABOVE ou BELOW
 * @param threshold    seuil
 * @param active       true tant qu'elle n'est ni déclenchée ni annulée
 * @param triggerPrice prix ayant déclenché l'alerte (NaN sinon)
 * @param createdAt    date de création (ms)
 * @param triggeredAt  date de déclenchement (0 sinon)
 * @param state        ACTIVE, TRIGGERED ou CANCELLED
 */
public record Alert(long id, String symbol, Condition condition, double threshold, boolean active,
                    double triggerPrice, long createdAt, long triggeredAt, String state)
        implements Serializable {

    public static final String ACTIVE = "ACTIVE";
    public static final String TRIGGERED = "TRIGGERED";
    public static final String CANCELLED = "CANCELLED";

    public static Alert create(long id, String symbol, Condition condition, double threshold) {
        return new Alert(id, symbol, condition, threshold, true, Double.NaN,
                System.currentTimeMillis(), 0, ACTIVE);
    }

    public Alert triggered(double price, long at) {
        return new Alert(id, symbol, condition, threshold, false, price, createdAt, at, TRIGGERED);
    }

    public Alert cancelled() {
        return new Alert(id, symbol, condition, threshold, false, triggerPrice, createdAt, triggeredAt, CANCELLED);
    }
}
