package com.marketpulse.common.config;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;

/**
 * Configuration réseau : SEUL endroit du code Java qui connaît les IPs, ports et groupes multicast.
 *
 * <p>Chaque valeur est lue, dans l'ordre : propriété système de même nom (-DMP_TICK_PORT=...,
 * utile pour les tests), puis variable d'environnement (fichier /etc/marketpulse/network.conf chargé
 * par systemd), puis valeur par défaut (plan d'adressage 10.10.0.0/24 de CLAUDE.md).</p>
 */
public final class NetConfig {

    // ---- Noms JMS (constantes : ce ne sont pas des adresses) ----
    public static final String ALERTS_TOPIC = "alerts.triggered";
    public static final String ORDERS_QUEUE = "orders.pending";

    // ---- Noms RMI ----
    public static final String RMI_ANALYTICS = "MarketAnalytics";
    public static final String RMI_TRADING = "TradingService";

    private NetConfig() {
    }

    // ---------------------------------------------------------------- lecture générique

    /** Valeur brute : propriété système, puis variable d'environnement, puis défaut. */
    public static String get(String key, String def) {
        String v = System.getProperty(key);
        if (v == null || v.isBlank()) {
            v = System.getenv(key);
        }
        return (v == null || v.isBlank()) ? def : v.trim();
    }

    public static int getInt(String key, int def) {
        String v = get(key, null);
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Valeur entière invalide pour " + key + " : " + v, e);
        }
    }

    // ---------------------------------------------------------------- VMs

    public static String collectHost() {
        return get("MP_COLLECT_HOST", "10.10.0.11");
    }

    public static String computeHost() {
        return get("MP_COMPUTE_HOST", "10.10.0.12");
    }

    public static String webHost() {
        return get("MP_WEB_HOST", "10.10.0.13");
    }

    public static String opsHost() {
        return get("MP_OPS_HOST", "10.10.0.14");
    }

    // ---------------------------------------------------------------- multicast

    public static String tickGroup() {
        return get("MP_TICK_GROUP", "239.1.1.1");
    }

    public static int tickPort() {
        return getInt("MP_TICK_PORT", 5000);
    }

    public static String heartbeatGroup() {
        return get("MP_HB_GROUP", "239.1.1.2");
    }

    public static int heartbeatPort() {
        return getInt("MP_HB_PORT", 5001);
    }

    /** TTL multicast : 1 = reste sur le réseau local des VMs (10.10.0.0/24). 0 = reste sur la machine (tests). */
    public static int multicastTtl() {
        return getInt("MP_MCAST_TTL", 1);
    }

    /** Intervalle entre deux heartbeats (ms). */
    public static int heartbeatIntervalMs() {
        return getInt("MP_HB_INTERVAL_MS", 2000);
    }

    /** Silence au-delà duquel le collecteur est déclaré hors ligne (ms). */
    public static int heartbeatTimeoutMs() {
        return getInt("MP_HB_TIMEOUT_MS", 6000);
    }

    /**
     * Interface réseau pour le multicast (nom comme "enp1s0" ou adresse IP). Sur les VMs on la fixe
     * explicitement (network.conf) pour ne pas dépendre du choix du système (docker0, etc.).
     */
    public static NetworkInterface multicastInterface() {
        String wanted = get("MP_MCAST_IFACE", "");
        try {
            if (!wanted.isEmpty()) {
                NetworkInterface ni = NetworkInterface.getByName(wanted);
                if (ni == null) {
                    ni = NetworkInterface.getByInetAddress(InetAddress.getByName(wanted));
                }
                if (ni == null) {
                    throw new IllegalStateException("Interface multicast introuvable : " + wanted);
                }
                return ni;
            }
            return defaultMulticastInterface();
        } catch (SocketException | java.net.UnknownHostException e) {
            throw new IllegalStateException("Impossible de résoudre l'interface multicast " + wanted, e);
        }
    }

    /** Première interface physique active avec IPv4 et multicast, sinon loopback. */
    static NetworkInterface defaultMulticastInterface() throws SocketException {
        NetworkInterface loopback = null;
        Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
        for (NetworkInterface ni : Collections.list(all)) {
            if (!ni.isUp()) {
                continue;
            }
            if (ni.isLoopback()) {
                loopback = ni;
                continue;
            }
            String n = ni.getName().toLowerCase(Locale.ROOT);
            boolean virtual = ni.isVirtual() || n.startsWith("docker") || n.startsWith("br-")
                    || n.startsWith("veth") || n.startsWith("virbr") || n.startsWith("tun")
                    || n.startsWith("tailscale") || n.startsWith("wg");
            boolean hasV4 = Collections.list(ni.getInetAddresses()).stream().anyMatch(a -> a instanceof Inet4Address);
            if (!virtual && hasV4 && ni.supportsMulticast()) {
                return ni;
            }
        }
        return loopback;
    }

    // ---------------------------------------------------------------- RMI

    public static int rmiRegistryPort() {
        return getInt("MP_RMI_REGISTRY_PORT", 1099);
    }

    public static int rmiObjectPort() {
        return getInt("MP_RMI_OBJECT_PORT", 1100);
    }

    /** Délai max de connexion / réponse RMI côté client (ms). */
    public static int rmiTimeoutMs() {
        return getInt("MP_RMI_TIMEOUT_MS", 3000);
    }

    // ---------------------------------------------------------------- JMS

    public static int jmsPort() {
        return getInt("MP_JMS_PORT", 61616);
    }

    /**
     * URL du broker ActiveMQ. Par défaut : failover vers vm-compute (reconnexion automatique,
     * envoi abandonné après 3 s si le broker est absent).
     */
    public static String jmsUrl() {
        return get("MP_JMS_URL", "failover:(tcp://" + computeHost() + ":" + jmsPort()
                + ")?initialReconnectDelay=1000&maxReconnectDelay=10000&timeout=3000");
    }

    public static String jmsUser() {
        return get("MP_JMS_USER", null);
    }

    public static String jmsPassword() {
        return get("MP_JMS_PASSWORD", null);
    }

    // ---------------------------------------------------------------- PostgreSQL

    /** URL JDBC ; la valeur "none" désactive la base (tests locaux). PostgreSQL tourne sur vm-compute. */
    public static String dbUrl() {
        return get("MP_DB_URL", "jdbc:postgresql://" + get("MP_DB_HOST", "localhost") + ":"
                + getInt("MP_DB_PORT", 5432) + "/" + get("MP_DB_NAME", "marketpulse"));
    }

    public static String dbUser() {
        return get("MP_DB_USER", "marketpulse");
    }

    public static String dbPassword() {
        return get("MP_DB_PASSWORD", "");
    }

    // ---------------------------------------------------------------- Web

    /** Adresse d'écoute de Javalin : 127.0.0.1 car seul Nginx (même VM) doit y accéder. */
    public static String webBind() {
        return get("MP_WEB_BIND", "127.0.0.1");
    }

    public static int webPort() {
        return getInt("MP_WEB_PORT", 7070);
    }

    // ---------------------------------------------------------------- Finnhub

    public static String finnhubWsUrl() {
        return get("MP_FINNHUB_WS_URL", "wss://ws.finnhub.io");
    }
}
