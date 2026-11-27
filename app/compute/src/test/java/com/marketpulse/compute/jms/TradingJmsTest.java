package com.marketpulse.compute.jms;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Alert;
import com.marketpulse.common.model.Condition;
import com.marketpulse.common.model.Order;
import com.marketpulse.common.model.OrderStatus;
import com.marketpulse.common.model.Side;
import com.marketpulse.common.model.Tick;
import com.marketpulse.compute.db.PgWriter;
import com.marketpulse.compute.rmi.TradingServiceImpl;
import com.marketpulse.compute.store.TickStore;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.jms.Connection;
import javax.jms.MapMessage;
import javax.jms.MessageConsumer;
import javax.jms.Session;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Tâche 5 : alerte déclenchée publiée sur le topic, ordres traités en FIFO par la queue (broker embarqué). */
class TradingJmsTest {

    private static int brokerCount;
    private String url;
    private TickStore store;
    private JmsConnection jms;
    private TradingServiceImpl trading;
    private AlertPublisher publisher;
    private OrderWorker worker;

    @BeforeEach
    void setUp() {
        url = "vm://mp-test-" + (++brokerCount) + "?broker.persistent=false&broker.useJmx=false";
        store = new TickStore();
        jms = new JmsConnection(url);
        trading = new TradingServiceImpl(store, new PgWriter("none"));
        publisher = new AlertPublisher(jms);
        worker = new OrderWorker(jms, trading::processOrder);
        trading.wire(publisher, worker);
        jms.start();
        waitFor(worker::isReady, 10_000);
    }

    @AfterEach
    void tearDown() {
        worker.close();
        publisher.close();
        jms.close();
    }

    private static void waitFor(BooleanSupplier cond, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (!cond.getAsBoolean() && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertTrue(cond.getAsBoolean(), "condition non atteinte en " + ms + " ms");
    }

    private void tick(String s, double p) {
        Tick t = new Tick(s, p, 1, System.currentTimeMillis(), 0, "FAKE");
        store.add(t);
        trading.onTick(t);
    }

    @Test
    void alertTriggersOnceAndIsPublishedOnTopic() throws Exception {
        Connection c = new ActiveMQConnectionFactory(url).createConnection();
        c.start();
        Session s = c.createSession(false, Session.AUTO_ACKNOWLEDGE);
        MessageConsumer sub = s.createConsumer(s.createTopic(NetConfig.ALERTS_TOPIC));
        Thread.sleep(200); // laisse le producteur d'alertes se créer

        long id = trading.createAlert("NVDA", Condition.ABOVE, 150);
        tick("NVDA", 149.99);
        assertTrue(trading.listAlerts().get(0).active());
        tick("NVDA", 150.10);
        tick("NVDA", 151.00); // ne doit pas redéclencher

        MapMessage m = (MapMessage) sub.receive(5000);
        assertNotNull(m, "alerte reçue sur le topic");
        assertEquals(id, m.getLong("id"));
        assertEquals("NVDA", m.getString("symbol"));
        assertEquals(150.10, m.getDouble("price"), 1e-9);
        assertNull(sub.receive(500), "une seule publication");

        Alert a = trading.listAlerts().get(0);
        assertEquals(Alert.TRIGGERED, a.state());
        assertFalse(a.active());
        c.close();
    }

    @Test
    void cancelledAlertNeverTriggers() {
        long id = trading.createAlert("AMD", Condition.BELOW, 100);
        trading.cancelAlert(id);
        tick("AMD", 90);
        assertEquals(Alert.CANCELLED, trading.listAlerts().get(0).state());
        assertThrows(IllegalArgumentException.class, () -> trading.cancelAlert(999));
    }

    @Test
    void orderGoesThroughQueueAndIsExecutedAtLastPrice() {
        tick("AAPL", 230.5);
        long id = trading.placeOrder(Order.request("AAPL", Side.BUY, 10));
        waitFor(() -> trading.listOrders(10).get(0).status() != OrderStatus.PENDING, 5000);
        Order o = trading.listOrders(10).get(0);
        assertEquals(id, o.id());
        assertEquals(OrderStatus.EXECUTED, o.status());
        assertEquals(230.5, o.executedPrice());
    }

    @Test
    void orderWithoutPriceIsRejected() {
        trading.placeOrder(Order.request("TSM", Side.SELL, 5));
        waitFor(() -> trading.listOrders(1).get(0).status() != OrderStatus.PENDING, 5000);
        assertEquals(OrderStatus.REJECTED, trading.listOrders(1).get(0).status());
    }

    @Test
    void ordersAreProcessedInFifoOrder() throws Exception {
        List<Long> processed = Collections.synchronizedList(new ArrayList<>());
        JmsConnection jms2 = new JmsConnection(url);
        OrderWorker fifo = new OrderWorker(jms2, processed::add);
        jms2.start();
        waitFor(fifo::isReady, 5000);
        // le worker du setUp écoute la même queue : on le coupe pour qu'il n'y ait qu'un consommateur
        worker.close();
        for (long i = 1; i <= 100; i++) {
            fifo.submit(Order.request("MSFT", Side.BUY, 1).withId(i));
        }
        waitFor(() -> processed.size() == 100, 10_000);
        for (int i = 0; i < 100; i++) {
            assertEquals(i + 1, processed.get(i), "ordre FIFO respecté");
        }
        fifo.close();
        jms2.close();
    }

    @Test
    void invalidRequestsRejected() {
        assertThrows(IllegalArgumentException.class, () -> trading.createAlert("BTC", Condition.ABOVE, 1));
        assertThrows(IllegalArgumentException.class, () -> trading.createAlert("NVDA", Condition.ABOVE, -1));
        assertThrows(IllegalArgumentException.class, () -> trading.createAlert("NVDA", null, 1));
        assertThrows(IllegalArgumentException.class, () -> trading.placeOrder(Order.request("NVDA", Side.BUY, 0)));
        assertThrows(IllegalArgumentException.class, () -> trading.placeOrder(Order.request("XX", Side.BUY, 1)));
    }

    @Test
    void orderRejectedWhenBrokerDown() {
        TradingServiceImpl alone = new TradingServiceImpl(store, new PgWriter("none"));
        JmsConnection dead = new JmsConnection("vm://nobroker?create=false");
        alone.wire(new AlertPublisher(dead), new OrderWorker(dead, alone::processOrder));
        alone.placeOrder(Order.request("NVDA", Side.BUY, 1));
        Order o = alone.listOrders(1).get(0);
        assertEquals(OrderStatus.REJECTED, o.status());
        assertTrue(o.message().contains("JMS"));
    }
}
