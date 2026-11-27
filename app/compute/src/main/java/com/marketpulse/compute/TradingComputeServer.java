package com.marketpulse.compute;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.compute.db.PgWriter;
import com.marketpulse.compute.jms.AlertPublisher;
import com.marketpulse.compute.jms.JmsConnection;
import com.marketpulse.compute.jms.OrderWorker;
import com.marketpulse.compute.rmi.TradingServiceImpl;

import java.io.IOException;

/** vm-compute complet : ComputeServer + TradingService RMI + ActiveMQ (alertes, ordres). */
public class TradingComputeServer extends ComputeServer {

    private final JmsConnection jms;
    private final TradingServiceImpl trading;
    private AlertPublisher alerts;
    private OrderWorker worker;

    public TradingComputeServer() {
        this(new PgWriter(), new JmsConnection());
    }

    public TradingComputeServer(PgWriter pg, JmsConnection jms) {
        super(pg);
        this.jms = jms;
        this.trading = new TradingServiceImpl(store, pg);
    }

    @Override
    protected void startServices() {
        trading.restore();
        alerts = new AlertPublisher(jms);
        worker = new OrderWorker(jms, trading::processOrder);
        trading.wire(alerts, worker);
        addTickListener(trading::onTick);
        jms.start();
    }

    @Override
    protected void bindAll() throws IOException {
        super.bindAll();
        bind(NetConfig.RMI_TRADING, trading);
    }

    public TradingServiceImpl trading() {
        return trading;
    }

    public JmsConnection jms() {
        return jms;
    }

    @Override
    public void close() {
        super.close();
        if (worker != null) {
            worker.close();
        }
        if (alerts != null) {
            alerts.close();
        }
        jms.close();
    }
}
