package com.marketpulse.web.jms;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.util.Logs;
import org.apache.activemq.ActiveMQConnectionFactory;

import javax.jms.Connection;
import javax.jms.JMSException;
import javax.jms.MapMessage;
import javax.jms.Message;
import javax.jms.Session;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Abonné JMS au topic {@code alerts.triggered} : chaque alerte déclenchée par vm-compute est poussée
 * aux navigateurs. Connexion en tâche de fond (transport failover : reconnexion automatique).
 */
public class AlertListener implements AutoCloseable {

    private static final Logger LOG = Logs.get(AlertListener.class);

    private final Consumer<Map<String, Object>> sink;
    private volatile Connection connection;
    private volatile boolean closed;
    private Thread thread;

    public AlertListener(Consumer<Map<String, Object>> sink) {
        this.sink = sink;
    }

    public void start() {
        thread = new Thread(this::connect, "jms-alert-listener");
        thread.setDaemon(true);
        thread.start();
    }

    private void connect() {
        String url = NetConfig.jmsUrl();
        while (!closed) {
            try {
                ActiveMQConnectionFactory f = new ActiveMQConnectionFactory(url);
                Connection c = f.createConnection(NetConfig.jmsUser(), NetConfig.jmsPassword());
                Session s = c.createSession(false, Session.AUTO_ACKNOWLEDGE);
                s.createConsumer(s.createTopic(NetConfig.ALERTS_TOPIC)).setMessageListener(this::onMessage);
                c.start();
                connection = c;
                LOG.info("Abonné au topic JMS " + NetConfig.ALERTS_TOPIC + " (" + url.replaceAll("\\?.*", "") + ")");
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

    public boolean connected() {
        return connection != null;
    }

    private void onMessage(Message msg) {
        try {
            MapMessage m = (MapMessage) msg;
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("id", m.getLong("id"));
            a.put("symbol", m.getString("symbol"));
            a.put("condition", m.getString("condition"));
            a.put("threshold", m.getDouble("threshold"));
            a.put("price", m.getDouble("price"));
            a.put("triggeredAt", m.getLong("triggeredAt"));
            LOG.info("Alerte reçue par JMS : " + a);
            sink.accept(a);
        } catch (JMSException | ClassCastException e) {
            LOG.warning("Message d'alerte invalide : " + e.getMessage());
        }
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
