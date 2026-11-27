package com.marketpulse.collector.source;

import com.marketpulse.common.model.Tick;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FinnhubMessageParserTest {

    @Test
    void parsesTradeMessageFromClaudeMd() {
        var p = FinnhubMessageParser.parse(
                "{\"type\":\"trade\",\"data\":[{\"s\":\"NVDA\",\"p\":142.37,\"v\":1200,\"t\":1764261600123}]}");
        assertEquals("trade", p.type());
        assertEquals(List.of(new Tick("NVDA", 142.37, 1200, 1764261600123L, 0, "FINNHUB")), p.ticks());
    }

    @Test
    void severalTradesAndUnknownSymbolsFiltered() {
        var p = FinnhubMessageParser.parse("{\"type\":\"trade\",\"data\":["
                + "{\"s\":\"AMD\",\"p\":120.5,\"v\":3.7,\"t\":1,\"c\":[\"1\"]},"
                + "{\"s\":\"BINANCE:BTCUSDT\",\"p\":1,\"v\":1,\"t\":1},"
                + "{\"s\":\"INTC\",\"p\":-2,\"v\":1,\"t\":1},"
                + "{\"s\":\"TSM\",\"p\":190.1,\"v\":0,\"t\":2}]}");
        assertEquals(2, p.ticks().size());
        assertEquals(4, p.ticks().get(0).volume()); // volume fractionnaire arrondi
        assertEquals("TSM", p.ticks().get(1).symbol());
    }

    @Test
    void pingIgnored() {
        var p = FinnhubMessageParser.parse("{\"type\":\"ping\"}");
        assertEquals("ping", p.type());
        assertTrue(p.ticks().isEmpty());
    }

    @Test
    void errorAndGarbage() {
        assertEquals("error", FinnhubMessageParser.parse("{\"type\":\"error\",\"msg\":\"Invalid token\"}").type());
        assertEquals("invalid", FinnhubMessageParser.parse("pas du json").type());
        assertEquals("invalid", FinnhubMessageParser.parse("[1,2]").type());
    }

    @Test
    void subscribeMessage() {
        assertEquals("{\"type\":\"subscribe\",\"symbol\":\"NVDA\"}", FinnhubMessageParser.subscribeMessage("NVDA"));
        assertThrows(IllegalArgumentException.class, () -> FinnhubMessageParser.subscribeMessage("BTC"));
    }

    @Test
    void finnhubSourceRequiresKey() {
        assertThrows(IllegalArgumentException.class, () -> new FinnhubSource(""));
        assertThrows(IllegalArgumentException.class, () -> new FinnhubSource(null));
    }

    @Test
    void fakeSourceGeneratesNineSymbols() {
        FakeSource f = new FakeSource(90, 42);
        List<Tick> out = new ArrayList<>();
        f.step(out::add, 9);
        assertEquals(9, out.stream().map(Tick::symbol).distinct().count());
        assertTrue(out.stream().allMatch(t -> t.price() > 0 && "FAKE".equals(t.source())));
    }
}
