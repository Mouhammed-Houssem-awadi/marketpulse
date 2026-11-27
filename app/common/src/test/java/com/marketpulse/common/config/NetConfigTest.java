package com.marketpulse.common.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NetConfigTest {

    @AfterEach
    void clean() {
        System.clearProperty("MP_TICK_PORT");
        System.clearProperty("MP_COMPUTE_HOST");
    }

    @Test
    void defaultsMatchClaudeMd() {
        assertEquals("239.1.1.1", NetConfig.tickGroup());
        assertEquals("239.1.1.2", NetConfig.heartbeatGroup());
        assertEquals(1099, NetConfig.rmiRegistryPort());
        assertEquals(1100, NetConfig.rmiObjectPort());
        assertEquals(2000, NetConfig.heartbeatIntervalMs());
        assertEquals(6000, NetConfig.heartbeatTimeoutMs());
    }

    @Test
    void systemPropertyOverrides() {
        System.setProperty("MP_TICK_PORT", "6000");
        System.setProperty("MP_COMPUTE_HOST", "127.0.0.1");
        assertEquals(6000, NetConfig.tickPort());
        assertTrue(NetConfig.jmsUrl().contains("tcp://127.0.0.1:61616"));
    }

    @Test
    void symbolsAreNine() {
        assertEquals(9, Symbols.ALL.size());
        assertEquals(Symbols.ALL.size(), Symbols.TECH.size() + Symbols.AI.size());
        assertEquals("IA", Symbols.sectorOf("NVDA"));
        assertEquals("Tech", Symbols.sectorOf("AAPL"));
        assertThrows(IllegalArgumentException.class, () -> Symbols.require("BTC"));
    }
}
