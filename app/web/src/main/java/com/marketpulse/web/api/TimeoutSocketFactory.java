package com.marketpulse.web.api;

import java.io.IOException;
import java.io.Serializable;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.rmi.server.RMISocketFactory;

/**
 * Sockets RMI avec délai de connexion et de lecture : si vm-compute tombe, le dashboard répond
 * « indisponible » en quelques secondes au lieu de rester bloqué.
 */
public class TimeoutSocketFactory extends RMISocketFactory implements Serializable {

    private final int timeoutMs;

    public TimeoutSocketFactory(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), timeoutMs);
        s.setSoTimeout(timeoutMs);
        return s;
    }

    @Override
    public ServerSocket createServerSocket(int port) throws IOException {
        return new ServerSocket(port);
    }
}
