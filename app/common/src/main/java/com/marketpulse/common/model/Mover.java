package com.marketpulse.common.model;

import java.io.Serializable;

/**
 * Variation d'un symbole depuis le premier tick de la séance.
 *
 * @param symbol     symbole
 * @param firstPrice premier prix de la séance
 * @param lastPrice  dernier prix
 * @param changePct  variation en pourcentage
 */
public record Mover(String symbol, double firstPrice, double lastPrice, double changePct) implements Serializable {
}
