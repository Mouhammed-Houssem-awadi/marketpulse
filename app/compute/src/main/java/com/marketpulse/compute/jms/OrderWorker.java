package com.marketpulse.compute.jms;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Order;
import com.marketpulse.common.util.Logs;

import javax.jms.DeliveryMode;
import javax.jms.JMSException;
import javax.jms.MapMessage;
import javax.jms.Message;
import javax.jms.MessageConsumer;
import javax.jms.MessageProducer;
import javax.jms.Session;
import java.util.function.LongConsumer;
import java.util.logging.Logger;

/**
 * Queue {@code orders.pending} (point à point, FIFO). Les ordres simulés y sont déposés par
 * TradingService, puis consommés UN PAR UN par ce worker (un seul consommateur = ordre d'arrivée
 * respecté). Messages persistants : un ordre en attente survit à un redémarrage du worker.
 */
public class OrderWorker implements AutoCloseable {

    private static final Logger LOG = Logs.get(OrderWorker.class);

    private final JmsConnection jms;
    private final LongConsumer processor;
    private volatile Session producerSession;
    private volatile MessageProducer producer;
    private Session consumerSession;
    private MessageConsumer consumer;

    /** processor : traitement d'un ordre à partir de son id (exécution simulée). */
    public OrderWorker(JmsConnection jms, LongConsumer processor) {
        this.jms = jms;
        this.processor = processor;
        jms.whenReady(c -> {
            try {
                Session ps = c.createSession(false, Session.AUTO_ACKNOWLEDGE);
                MessageProducer p = ps.createProducer(ps.createQueue(NetConfig.ORDERS_QUEUE));
                p.setDeliveryMode(DeliveryMode.PERSISTENT);
                synchronized (this) {
                    producerSession = ps;
                    producer = p;
                }
                consumerSession = c.createSession(false, Session.CLIENT_ACKNOWLEDGE);
                consumer = consumerSession.createConsumer(consumerSession.createQueue(NetConfig.ORDERS_QUEUE));
                consumer.setMessageListener(this::onMessage);
                LOG.info("Worker d'ordres à l'écoute de la queue " + NetConfig.ORDERS_QUEUE);
            } catch (JMSException e) {
                LOG.warning("Initialisation de la queue d'ordres impossible : " + e.getMessage());
            }
        });
    }

    public boolean isReady() {
        return producer != null;
    }

    /** Dépose l'ordre dans la queue. Lève JMSException si le broker est indisponible. */
    public synchronized void submit(Order o) throws JMSException {
        if (producer == null) {
            throw new JMSException("broker JMS indisponible");
        }
        MapMessage m = producerSession.createMapMessage();
        m.setLong("orderId", o.id());
        m.setString("symbol", o.symbol());
        m.setString("side", o.side().name());
        m.setInt("quantity", o.quantity());
        producer.send(m);
    }

    private void onMessage(Message msg) {
        try {
            long id = ((MapMessage) msg).getLong("orderId");
            processor.accept(id);
            msg.acknowledge();
        } catch (JMSException | RuntimeException e) {
            LOG.warning("Traitement d'un ordre échoué : " + e.getMessage());
            try {
                msg.acknowledge(); // pas de boucle de redélivrance infinie sur un message invalide
            } catch (JMSException ignored) {
                // rien à faire
            }
        }
    }

    @Override
    public void close() {
        try {
            if (consumer != null) {
                consumer.close();
            }
        } catch (JMSException ignored) {
            // arrêt
        }
    }
}
