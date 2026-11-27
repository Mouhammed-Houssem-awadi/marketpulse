package com.marketpulse.common.model;

/** Condition d'une alerte de prix. */
public enum Condition {
    /** Déclenche quand le prix devient supérieur ou égal au seuil. */
    ABOVE,
    /** Déclenche quand le prix devient inférieur ou égal au seuil. */
    BELOW;

    public boolean isMet(double price, double threshold) {
        return this == ABOVE ? price >= threshold : price <= threshold;
    }
}
