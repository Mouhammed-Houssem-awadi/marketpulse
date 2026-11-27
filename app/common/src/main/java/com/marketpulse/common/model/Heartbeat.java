package com.marketpulse.common.model;

/**
 * Battement de cœur émis par le collecteur toutes les 2 s sur le groupe heartbeat.
 *
 * @param sourceId     identifiant de l'émetteur (ex. collector-finnhub)
 * @param timestamp    horodatage d'émission (ms)
 * @param seq          numéro de séquence propre aux heartbeats
 * @param wsConnected  true si la WebSocket Finnhub est connectée
 */
public record Heartbeat(String sourceId, long timestamp, long seq, boolean wsConnected) {
}
