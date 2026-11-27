package com.marketpulse.common.config;

import java.util.List;
import java.util.Map;

/**
 * Les 9 symboles suivis. SEUL endroit où ils sont définis (cf. CLAUDE.md, section 2).
 */
public final class Symbols {

    public static final String SECTOR_TECH = "Tech";
    public static final String SECTOR_AI = "IA";

    /** Tech : AAPL, MSFT, GOOGL, AMZN, META. */
    public static final List<String> TECH = List.of("AAPL", "MSFT", "GOOGL", "AMZN", "META");
    /** IA / Puces : NVDA, AMD, INTC, TSM. */
    public static final List<String> AI = List.of("NVDA", "AMD", "INTC", "TSM");
    /** Tous les symboles, dans l'ordre d'affichage. */
    public static final List<String> ALL = List.of("AAPL", "MSFT", "GOOGL", "AMZN", "META",
            "NVDA", "AMD", "INTC", "TSM");

    /** Secteur -> symboles. */
    public static final Map<String, List<String>> SECTORS = Map.of(SECTOR_TECH, TECH, SECTOR_AI, AI);

    private Symbols() {
    }

    public static boolean isKnown(String symbol) {
        return symbol != null && ALL.contains(symbol);
    }

    /** Lève IllegalArgumentException si le symbole n'est pas suivi. */
    public static String require(String symbol) {
        if (!isKnown(symbol)) {
            throw new IllegalArgumentException("Symbole inconnu : " + symbol);
        }
        return symbol;
    }

    public static String sectorOf(String symbol) {
        if (TECH.contains(symbol)) {
            return SECTOR_TECH;
        }
        if (AI.contains(symbol)) {
            return SECTOR_AI;
        }
        throw new IllegalArgumentException("Symbole inconnu : " + symbol);
    }
}
