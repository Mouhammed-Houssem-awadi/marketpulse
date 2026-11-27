package com.marketpulse.compute.rmi;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.rmi.MarketAnalytics;
import com.marketpulse.compute.ComputeServer;
import com.marketpulse.compute.db.PgWriter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.rmi.registry.LocateRegistry;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Livrable tâche 4 : moyenne mobile, volatilité et corrélation appelées À DISTANCE (vrai RMI TCP). */
class RmiRemoteCallTest {

    static int registryPort;

    static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    @BeforeAll
    static void config() throws IOException {
        registryPort = freePort();
        System.setProperty("MP_RMI_REGISTRY_PORT", String.valueOf(registryPort));
        System.setProperty("MP_RMI_OBJECT_PORT", String.valueOf(freePort()));
        System.setProperty("MP_TICK_GROUP", "239.255.73.1");
        System.setProperty("MP_TICK_PORT", String.valueOf(47301));
        System.setProperty("MP_MCAST_TTL", "0");
        System.setProperty("java.rmi.server.hostname", "127.0.0.1");
    }

    @AfterAll
    static void clean() {
        for (String k : List.of("MP_RMI_REGISTRY_PORT", "MP_RMI_OBJECT_PORT", "MP_TICK_GROUP", "MP_TICK_PORT",
                "MP_MCAST_TTL")) {
            System.clearProperty(k);
        }
    }

    @Test
    void remoteCalls() throws Exception {
        try (ComputeServer server = new ComputeServer(new PgWriter("none")).start()) {
            for (int i = 1; i <= 100; i++) {
                server.store().add(new Tick("NVDA", 100 + i, 1, 1_764_261_600_000L + i * 1000L, i, "FAKE"));
                server.store().add(new Tick("AMD", 50 + i * 0.5, 1, 1_764_261_600_000L + i * 1000L, i, "FAKE"));
            }
            MarketAnalytics remote = (MarketAnalytics) LocateRegistry.getRegistry("127.0.0.1", registryPort)
                    .lookup(NetConfig.RMI_ANALYTICS);
            assertEquals(198.0, remote.movingAverage("NVDA", 5), 1e-9); // 196..200
            assertTrue(remote.volatility("NVDA", 20) > 0);
            assertTrue(remote.correlation("NVDA", "AMD", 10) > 0.9);
            assertEquals(2, remote.sectorPerformance().size());
            assertFalse(remote.topMovers(1).isEmpty());
            // erreur métier propagée au client
            assertThrows(IllegalArgumentException.class, () -> remote.movingAverage("BTC", 5));
        }
    }
}
