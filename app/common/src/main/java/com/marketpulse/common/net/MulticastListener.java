package com.marketpulse.common.net;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.util.Logs;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Abonné générique à un groupe multicast (MulticastSocket.joinGroup). Un thread dédié lit les
 * datagrammes et transmet chaque trame texte au consommateur. Utilisé par vm-compute et vm-web.
 */
public class MulticastListener implements AutoCloseable {

    private static final Logger LOG = Logs.get(MulticastListener.class);

    private final String name;
    private final InetAddress group;
    private final int port;
    private final NetworkInterface iface;
    private final Consumer<String> consumer;
    private volatile boolean running;
    private MulticastSocket socket;
    private Thread thread;

    public MulticastListener(String name, String group, int port, Consumer<String> consumer) {
        try {
            this.group = InetAddress.getByName(group);
        } catch (IOException e) {
            throw new IllegalArgumentException("Groupe multicast invalide : " + group, e);
        }
        if (!this.group.isMulticastAddress()) {
            throw new IllegalArgumentException(group + " n'est pas une adresse multicast");
        }
        this.name = name;
        this.port = port;
        this.iface = NetConfig.multicastInterface();
        this.consumer = consumer;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        socket = new MulticastSocket(port); // écoute sur 0.0.0.0:port, SO_REUSEADDR actif
        socket.setReceiveBufferSize(1 << 20);
        socket.setSoTimeout(1000);
        if (iface != null) {
            socket.setNetworkInterface(iface);
        }
        socket.joinGroup(new InetSocketAddress(group, port), iface);
        running = true;
        thread = new Thread(this::loop, "mcast-" + name);
        thread.setDaemon(true);
        thread.start();
        LOG.info(() -> "Abonné " + name + " : groupe " + group.getHostAddress() + ":" + port
                + " via " + (iface == null ? "interface par défaut" : iface.getName()));
    }

    private void loop() {
        byte[] buf = new byte[512];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);
        while (running) {
            try {
                packet.setLength(buf.length);
                socket.receive(packet);
                String frame = new String(packet.getData(), packet.getOffset(), packet.getLength(),
                        java.nio.charset.StandardCharsets.US_ASCII);
                try {
                    consumer.accept(frame);
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Trame ignorée (" + name + ") : " + e.getMessage());
                }
            } catch (SocketTimeoutException e) {
                // permet de vérifier régulièrement le drapeau running
            } catch (SocketException e) {
                if (running) {
                    LOG.log(Level.WARNING, "Erreur socket " + name, e);
                }
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Erreur de réception " + name, e);
            }
        }
    }

    @Override
    public synchronized void close() {
        running = false;
        if (socket != null) {
            try {
                socket.leaveGroup(new InetSocketAddress(group, port), iface);
            } catch (IOException ignored) {
                // fermeture
            }
            socket.close();
        }
        if (thread != null) {
            try {
                thread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
