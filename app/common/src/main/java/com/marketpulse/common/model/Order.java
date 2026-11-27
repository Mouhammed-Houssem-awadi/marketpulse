package com.marketpulse.common.model;

import java.io.Serializable;

/**
 * Ordre d'achat/vente SIMULÉ. Aucun lien avec un broker : l'exécution se fait au dernier prix connu.
 *
 * @param id            identifiant (0 avant enregistrement par le serveur)
 * @param symbol        symbole
 * @param side          BUY ou SELL
 * @param quantity      quantité (> 0)
 * @param status        statut courant
 * @param executedPrice prix d'exécution simulé (NaN tant que non exécuté)
 * @param createdAt     date de création (ms)
 * @param executedAt    date de traitement par le worker (0 tant que non traité)
 * @param message       détail (motif de rejet, etc.)
 */
public record Order(long id, String symbol, Side side, int quantity, OrderStatus status,
                    double executedPrice, long createdAt, long executedAt, String message)
        implements Serializable {

    /** Nouvel ordre à envoyer au serveur (id et statut attribués côté serveur). */
    public static Order request(String symbol, Side side, int quantity) {
        return new Order(0, symbol, side, quantity, OrderStatus.PENDING, Double.NaN,
                System.currentTimeMillis(), 0, "");
    }

    public Order withId(long newId) {
        return new Order(newId, symbol, side, quantity, status, executedPrice, createdAt, executedAt, message);
    }

    public Order executed(double price, long at) {
        return new Order(id, symbol, side, quantity, OrderStatus.EXECUTED, price, createdAt, at, "exécuté (simulé)");
    }

    public Order rejected(String reason, long at) {
        return new Order(id, symbol, side, quantity, OrderStatus.REJECTED, Double.NaN, createdAt, at, reason);
    }
}
