package com.marketpulse.common.codec;

import com.marketpulse.common.model.Heartbeat;
import com.marketpulse.common.model.Tick;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class TickCodecTest {

    @Test
    void encodeMatchesDocumentedFormat() {
        Tick t = new Tick("NVDA", 142.37, 1200, 1764261600123L, 48211, "FINNHUB");
        assertEquals("TICK|NVDA|142.37|1200|1764261600123|48211|FINNHUB", TickCodec.encode(t));
    }

    @Test
    void roundTrip() {
        Tick t = new Tick("GOOGL", 171.055, 37, 1764261600999L, 7, "FINNHUB");
        Tick back = TickCodec.decode(TickCodec.encode(t));
        assertEquals(t, back);
    }

    @Test
    void roundTripBytesStaysUnder100Bytes() {
        Tick t = new Tick("TSM", 1234567.123456, Long.MAX_VALUE, 9999999999999L, 123456789012L, "FINNHUB");
        byte[] b = TickCodec.encodeBytes(t);
        assertTrue(b.length < 100, "trame de " + b.length + " octets");
        assertEquals(t, TickCodec.decode(b, 0, b.length));
    }

    @Test
    void priceHasNoScientificNotation() {
        assertEquals("100", TickCodec.formatPrice(100.0));
        assertEquals("0.0001", TickCodec.formatPrice(0.0001));
        assertEquals("142.5", TickCodec.formatPrice(142.50));
    }

    @Test
    void decodeToleratesTrailingNewline() {
        Tick t = TickCodec.decode("TICK|AMD|120.5|10|1|2|FINNHUB\n");
        assertEquals("AMD", t.symbol());
        assertEquals(120.5, t.price());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "TICK|NVDA|142.37|1200|1764261600123|48211",          // 6 champs
            "TICK|NVDA|142.37|1200|1764261600123|48211|FINNHUB|X", // 8 champs
            "TACK|NVDA|142.37|1200|1764261600123|48211|FINNHUB",  // mauvais type
            "TICK|nvda|142.37|1200|1764261600123|48211|FINNHUB",  // symbole minuscule
            "TICK|NVDA|abc|1200|1764261600123|48211|FINNHUB",     // prix non numérique
            "TICK|NVDA|-1|1200|1764261600123|48211|FINNHUB",      // prix négatif
            "TICK|NVDA|NaN|1200|1764261600123|48211|FINNHUB",     // NaN
            "TICK|NVDA|142.37|12.5|1764261600123|48211|FINNHUB",  // volume décimal
            "TICK|NVDA|142.37|1200|1764261600123|-4|FINNHUB",     // séquence négative
            "TICK|NVDA|142.37|1200|1764261600123|48211|FIN HUB",  // source avec espace
            "HB|collector|1|2|UP"                                  // heartbeat décodé comme tick
    })
    void invalidFramesAreRejected(String frame) {
        assertThrows(InvalidFrameException.class, () -> TickCodec.decode(frame));
    }

    @Test
    void nullFrameRejected() {
        assertThrows(InvalidFrameException.class, () -> TickCodec.decode((String) null));
    }

    @Test
    void tooLongFrameRejected() {
        String longSource = "X".repeat(120);
        assertThrows(InvalidFrameException.class,
                () -> TickCodec.decode("TICK|NVDA|1|1|1|1|" + longSource));
    }

    @Test
    void encodeRejectsInvalidTick() {
        assertThrows(InvalidFrameException.class,
                () -> TickCodec.encode(new Tick("NV|DA", 1, 1, 1, 1, "FINNHUB")));
        assertThrows(InvalidFrameException.class,
                () -> TickCodec.encode(new Tick("NVDA", Double.NaN, 1, 1, 1, "FINNHUB")));
        assertThrows(InvalidFrameException.class,
                () -> TickCodec.encode(new Tick("NVDA", 1, 1, 1, 1, "FIN|HUB")));
    }

    @Test
    void heartbeatRoundTrip() {
        Heartbeat hb = new Heartbeat("collector-finnhub", 1764261600123L, 42, true);
        String f = TickCodec.encodeHeartbeat(hb);
        assertEquals("HB|collector-finnhub|1764261600123|42|UP", f);
        assertEquals(hb, TickCodec.decodeHeartbeat(f));
        Heartbeat down = new Heartbeat("c", 1, 2, false);
        assertEquals(down, TickCodec.decodeHeartbeat(TickCodec.encodeHeartbeat(down)));
    }

    @Test
    void invalidHeartbeatRejected() {
        assertThrows(InvalidFrameException.class, () -> TickCodec.decodeHeartbeat("HB|c|1|2|MAYBE"));
        assertThrows(InvalidFrameException.class, () -> TickCodec.decodeHeartbeat("HB|c|x|2|UP"));
        assertThrows(InvalidFrameException.class,
                () -> TickCodec.decodeHeartbeat("TICK|NVDA|142.37|1200|1764261600123|48211|FINNHUB"));
    }
}
