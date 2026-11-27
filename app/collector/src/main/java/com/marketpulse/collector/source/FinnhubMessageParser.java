package com.marketpulse.collector.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.model.Tick;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Décodage des messages WebSocket Finnhub.
 * <pre>{"type":"trade","data":[{"s":"NVDA","p":142.37,"v":1200,"t":1764261600123}]}</pre>
 * Les messages "ping" sont ignorés ; les messages "error" sont signalés.
 */
public final class FinnhubMessageParser {

    public static final String SOURCE = "FINNHUB";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private FinnhubMessageParser() {
    }

    /** Résultat : liste de ticks (éventuellement vide) et type de message. */
    public record Parsed(String type, List<Tick> ticks, String error) {
    }

    public static Parsed parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (IOException e) {
            return new Parsed("invalid", List.of(), "JSON invalide : " + e.getMessage());
        }
        if (root == null || !root.isObject()) {
            return new Parsed("invalid", List.of(), "message non objet");
        }
        String type = root.path("type").asText("");
        switch (type) {
            case "ping":
                return new Parsed("ping", List.of(), null);
            case "error":
                return new Parsed("error", List.of(), root.path("msg").asText("erreur inconnue"));
            case "trade":
                break;
            default:
                return new Parsed(type.isEmpty() ? "unknown" : type, List.of(), null);
        }
        List<Tick> ticks = new ArrayList<>();
        for (JsonNode d : root.path("data")) {
            String s = d.path("s").asText(null);
            double p = d.path("p").asDouble(Double.NaN);
            double v = d.path("v").asDouble(0);
            long t = d.path("t").asLong(-1);
            // On ne garde que les 9 symboles suivis et des valeurs plausibles.
            if (Symbols.isKnown(s) && Double.isFinite(p) && p > 0 && t >= 0) {
                ticks.add(new Tick(s, p, Math.max(0, Math.round(v)), t, 0, SOURCE));
            }
        }
        return new Parsed("trade", ticks, null);
    }

    public static String subscribeMessage(String symbol) {
        return "{\"type\":\"subscribe\",\"symbol\":\"" + Symbols.require(symbol) + "\"}";
    }
}
