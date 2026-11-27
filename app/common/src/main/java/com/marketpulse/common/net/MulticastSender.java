package com.marketpulse.common.net;

import com.marketpulse.common.config.NetConfig;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;

/** Émetteur multicast (une émission, N abonnés). Utilisé par le collecteur pour ticks et heartbeats. */
public class MulticastSender implements AutoCloseable {

    private final InetAddress group;
    private final int port;
    private final MulticastSocket socket;

    public MulticastSender(String group, int port) throws IOException {
        this.group = InetAddress.getByName(group);
        if (!this.group.isMulticastAddress()) {
            throw new IllegalArgumentException(group + " n'est pas une adresse multicast");
        }
        this.port = port;
        this.socket = new MulticastSocket();
        this.socket.setTimeToLive(NetConfig.multicastTtl());
        NetworkInterface iface = NetConfig.multicastInterface();
        if (iface != null) {
            this.socket.setNetworkInterface(iface);
        }
    }

    public void send(byte[] data) throws IOException {
        socket.send(new DatagramPacket(data, data.length, group, port));
    }

    public String describe() {
        return group.getHostAddress() + ":" + port;
    }

    @Override
    public void close() {
        socket.close();
    }
}
