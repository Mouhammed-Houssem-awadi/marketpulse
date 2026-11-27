package com.marketpulse.compute.jms;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Alert;
import com.marketpulse.common.util.Logs;

import javax.jms.DeliveryMode;
import javax.jms.JMSException;
import javax.jms.MapMessage;
import javax.jms.MessageProducer;
import javax.jms.Session;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

/**
 * Publie les alertes déclenchées sur le topic {@code alerts.triggered} (publish/subscribe : tous les
 * dashboards abonnés la reçoivent). Envoi sur un thread dédié pour ne jamais ralentir le flux multicast.
 */
public class AlertPublisher implements AutoCloseable {

    private static final Logger LOG = Logs.get(AlertPublisher.class);

    private final JmsConnection jms;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "jms-alerts");
        t.setDaemon(true);
        return t;
    });
    private Session session;
    private MessageProducer producer;

    public AlertPublisher(JmsConnection jms) {
        this.jms = jms;
        jms.whenReady(c -> exec.execute(() -> {
            try {
                session = c.createSession(false, Session.AUTO_ACKNOWLEDGE);
                producer = session.createProducer(session.createTopic(NetConfig.ALERTS_TOPIC));
                producer.setDeliveryMode(DeliveryMode.NON_PERSISTENT);
                producer.setTimeToLive(60_000); // une alerte vieille d'une minute n'a plus d'intérêt
            } catch (JMSException e) {
                LOG.warning("Création du producteur d'alertes impossible : " + e.getMessage());
            }
        }));
    }

    public void publish(Alert a) {
        exec.execute(() -> {
            if (producer == null) {
                LOG.warning("Alerte #" + a.id() + " non publiée : broker JMS indisponible");
                return;
            }
            try {
                MapMessage m = session.createMapMessage();
                m.setLong("id", a.id());
                m.setString("symbol", a.symbol());
                m.setString("condition", a.condition().name());
                m.setDouble("threshold", a.threshold());
                m.setDouble("price", a.triggerPrice());
                m.setLong("triggeredAt", a.triggeredAt());
                producer.send(m);
                LOG.info("Alerte #" + a.id() + " publiée sur " + NetConfig.ALERTS_TOPIC + " : " + a.symbol() + " "
                        + a.condition() + " " + a.threshold() + " (prix " + a.triggerPrice() + ")");
            } catch (JMSException e) {
                LOG.warning("Publication de l'alerte #" + a.id() + " échouée : " + e.getMessage());
            }
        });
    }

    @Override
    public void close() {
        exec.shutdownNow();
    }
}
