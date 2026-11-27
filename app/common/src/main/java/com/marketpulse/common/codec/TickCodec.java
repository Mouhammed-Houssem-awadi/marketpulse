package com.marketpulse.common.codec;

import com.marketpulse.common.model.Heartbeat;
import com.marketpulse.common.model.Tick;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * SEUL endroit qui connaît le format des trames UDP (cf. CLAUDE.md, « Format d'une trame UDP »).
 *
 * <pre>
 * TICK|NVDA|142.37|1200|1764261600123|48211|FINNHUB
 *      type|symbole|prix|volume|horodatage ms|numéro de séquence|source
 *
 * HB|collector-finnhub|1764261600123|42|UP
 *      type|émetteur|horodatage ms|numéro de séquence|UP (WebSocket Finnhub connectée) ou DOWN
 * </pre>
 *
 * Texte ASCII, une ligne, moins de 100 octets.
 */
public final class TickCodec {

    public static final String TICK = "TICK";
    public static final String HB = "HB";
    public static final int MAX_FRAME_BYTES = 100;

    private static final String SEP = "|";
    private static final Pattern SPLIT = Pattern.compile("|", Pattern.LITERAL);
    private static final Pattern SYMBOL = Pattern.compile("[A-Z][A-Z0-9.]{0,9}");
    private static final Pattern SOURCE = Pattern.compile("[A-Za-z0-9_.-]{1,20}");

    private TickCodec() {
    }

    // ------------------------------------------------------------------ ticks

    public static String encode(Tick t) {
        if (t == null || t.symbol() == null || !SYMBOL.matcher(t.symbol()).matches()) {
            throw new InvalidFrameException("Symbole invalide : " + (t == null ? null : t.symbol()));
        }
        if (t.source() == null || !SOURCE.matcher(t.source()).matches()) {
            throw new InvalidFrameException("Source invalide : " + t.source());
        }
        if (!Double.isFinite(t.price()) || t.price() <= 0) {
            throw new InvalidFrameException("Prix invalide : " + t.price());
        }
        if (t.volume() < 0 || t.seq() < 0 || t.timestamp() < 0) {
            throw new InvalidFrameException("Volume, séquence ou horodatage négatif");
        }
        String frame = TICK + SEP + t.symbol() + SEP + formatPrice(t.price()) + SEP + t.volume() + SEP
                + t.timestamp() + SEP + t.seq() + SEP + t.source();
        if (frame.length() >= MAX_FRAME_BYTES) {
            throw new InvalidFrameException("Trame trop longue (" + frame.length() + " octets)");
        }
        return frame;
    }

    public static byte[] encodeBytes(Tick t) {
        return encode(t).getBytes(StandardCharsets.US_ASCII);
    }

    public static Tick decode(String frame) {
        String[] f = split(frame, 7, TICK);
        String symbol = f[1];
        if (!SYMBOL.matcher(symbol).matches()) {
            throw new InvalidFrameException("Symbole invalide : " + symbol);
        }
        if (!SOURCE.matcher(f[6]).matches()) {
            throw new InvalidFrameException("Source invalide : " + f[6]);
        }
        try {
            double price = Double.parseDouble(f[2]);
            long volume = Long.parseLong(f[3]);
            long ts = Long.parseLong(f[4]);
            long seq = Long.parseLong(f[5]);
            if (!Double.isFinite(price) || price <= 0 || volume < 0 || ts < 0 || seq < 0) {
                throw new InvalidFrameException("Valeur hors limites : " + frame);
            }
            return new Tick(symbol, price, volume, ts, seq, f[6]);
        } catch (NumberFormatException e) {
            throw new InvalidFrameException("Nombre invalide dans la trame : " + frame, e);
        }
    }

    public static Tick decode(byte[] data, int offset, int length) {
        return decode(new String(data, offset, length, StandardCharsets.US_ASCII));
    }

    // ------------------------------------------------------------------ heartbeats

    public static String encodeHeartbeat(Heartbeat hb) {
        if (hb.sourceId() == null || !SOURCE.matcher(hb.sourceId()).matches()) {
            throw new InvalidFrameException("Émetteur invalide : " + hb.sourceId());
        }
        return HB + SEP + hb.sourceId() + SEP + hb.timestamp() + SEP + hb.seq() + SEP
                + (hb.wsConnected() ? "UP" : "DOWN");
    }

    public static byte[] encodeHeartbeatBytes(Heartbeat hb) {
        return encodeHeartbeat(hb).getBytes(StandardCharsets.US_ASCII);
    }

    public static Heartbeat decodeHeartbeat(String frame) {
        String[] f = split(frame, 5, HB);
        if (!SOURCE.matcher(f[1]).matches()) {
            throw new InvalidFrameException("Émetteur invalide : " + f[1]);
        }
        if (!"UP".equals(f[4]) && !"DOWN".equals(f[4])) {
            throw new InvalidFrameException("État invalide : " + f[4]);
        }
        try {
            return new Heartbeat(f[1], Long.parseLong(f[2]), Long.parseLong(f[3]), "UP".equals(f[4]));
        } catch (NumberFormatException e) {
            throw new InvalidFrameException("Nombre invalide dans le heartbeat : " + frame, e);
        }
    }

    public static Heartbeat decodeHeartbeat(byte[] data, int offset, int length) {
        return decodeHeartbeat(new String(data, offset, length, StandardCharsets.US_ASCII));
    }

    // ------------------------------------------------------------------ outils

    private static String[] split(String frame, int expectedFields, String type) {
        if (frame == null || frame.isEmpty()) {
            throw new InvalidFrameException("Trame vide");
        }
        if (frame.length() >= MAX_FRAME_BYTES) {
            throw new InvalidFrameException("Trame trop longue (" + frame.length() + " octets)");
        }
        String trimmed = frame.strip();
        String[] f = SPLIT.split(trimmed, -1);
        if (f.length != expectedFields) {
            throw new InvalidFrameException("Nombre de champs " + f.length + " au lieu de " + expectedFields
                    + " : " + trimmed);
        }
        if (!type.equals(f[0])) {
            throw new InvalidFrameException("Type " + f[0] + " au lieu de " + type);
        }
        return f;
    }

    /** Prix sans notation scientifique ni zéros inutiles : 142.37, 0.5, 100. */
    static String formatPrice(double price) {
        BigDecimal bd = BigDecimal.valueOf(price).stripTrailingZeros();
        if (bd.scale() > 6) {
            bd = bd.setScale(6, java.math.RoundingMode.HALF_UP).stripTrailingZeros();
        }
        if (bd.scale() < 0) {
            bd = bd.setScale(0);
        }
        return bd.toPlainString();
    }
}
