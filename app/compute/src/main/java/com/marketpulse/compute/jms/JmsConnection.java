package com.marketpulse.compute.jms;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.util.Logs;
import org.apache.activemq.ActiveMQConnectionFactory;

import javax.jms.Connection;
import javax.jms.JMSException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Connexion au broker ActiveMQ ouverte en arrière-plan (le transport failover attend le broker
 * sans bloquer le démarrage de vm-compute ; il se reconnecte seul après une coupure).
 */
public class JmsConnection implements AutoCloseable {

    private static final Logger LOG = Logs.get(JmsConnection.class);

    private final String url;
    private volatile Connection connection;
    private volatile boolean closed;
    private final List<Consumer<Connection>> onReady = new CopyOnWriteArrayList<>();
    private Thread thread;

    public JmsConnection() {
        this(NetConfig.jmsUrl());
    }

    public JmsConnection(String url) {
        this.url = url;
    }

    /** Action exécutée une fois la connexion établie (création des sessions, consommateurs...). */
    public void whenReady(Consumer<Connection> action) {
        onReady.add(action);
        Connection c = connection;
        if (c != null) {
            action.accept(c);
        }
    }

    public void start() {
        thread = new Thread(this::connect, "jms-connect");
        thread.setDaemon(true);
        thread.start();
    }

    private void connect() {
        while (!closed) {
            try {
                ActiveMQConnectionFactory f = new ActiveMQConnectionFactory(url);
                // Les messages échangés sont des MapMessage : aucun objet Java désérialisé.
                f.setTrustAllPackages(false);
                Connection c = f.createConnection(NetConfig.jmsUser(), NetConfig.jmsPassword());
                c.start();
                connection = c;
                LOG.info("Connecté au broker JMS " + url.replaceAll("\\?.*", ""));
                for (Consumer<Connection> a : onReady) {
                    a.accept(c);
                }
                return;
            } catch (JMSException | RuntimeException e) {
                LOG.warning("Broker JMS indisponible (" + e.getMessage() + "), nouvel essai dans 5 s");
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    public boolean isReady() {
        return connection != null;
    }

    public Connection connection() {
        return connection;
    }

    @Override
    public void close() {
        closed = true;
        if (thread != null) {
            thread.interrupt();
        }
        Connection c = connection;
        if (c != null) {
            try {
                c.close();
            } catch (JMSException ignored) {
                // arrêt
            }
        }
    }
}
