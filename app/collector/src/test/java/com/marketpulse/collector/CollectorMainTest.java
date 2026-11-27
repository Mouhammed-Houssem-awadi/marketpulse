package com.marketpulse.collector;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CollectorMainTest {

    @Test
    void finnhubIsTheDefaultSource() {
        assertEquals("finnhub", CollectorMain.Options.parse(new String[0]).source());
    }

    @Test
    void fakeOnlyWhenExplicit() {
        assertEquals("fake", CollectorMain.Options.parse(new String[]{"--source=fake", "--rate=100"}).source());
        assertThrows(IllegalArgumentException.class,
                () -> CollectorMain.Options.parse(new String[]{"--source=binance"}));
        assertThrows(IllegalArgumentException.class,
                () -> CollectorMain.Options.parse(new String[]{"--source=replay"}));
    }
}
