package com.marketpulse.web;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.net.HeartbeatMonitor;
import com.marketpulse.common.net.SequenceTracker;
import com.marketpulse.common.util.Logs;
import com.marketpulse.web.gateway.GatewayState;
import com.marketpulse.web.gateway.MulticastSubscriber;
import com.marketpulse.web.gateway.WsBroadcaster;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.staticfiles.Location;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;

/** Assemble la Web Gateway et le dashboard (Javalin). Séparé de WebMain pour les tests. */
public class WebApp implements AutoCloseable {

    private static final Logger LOG = Logs.get(WebApp.class);

    private final GatewayState state = new GatewayState();
    private final WsBroadcaster broadcaster;
    private final MulticastSubscriber subscriber;
    private Javalin app;

    public WebApp() {
        this.broadcaster = new WsBroadcaster(this::status);
        this.subscriber = new MulticastSubscriber(t -> {
            state.onTick(t);
            broadcaster.onTick(t);
        }, online -> broadcaster.publish("collector", Map.of("online", online)));
    }

    public WebApp start(String host, int port) throws IOException {
        subscriber.start();
        app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            config.staticFiles.add(sf -> {
                sf.hostedPath = "/assets";
                sf.directory = "/public/assets";
                sf.location = Location.CLASSPATH;
            });
        });
        routes(app);
        app.start(host, port);
        LOG.info("Dashboard sur http://" + host + ":" + app.port() + " (derrière Nginx en production)");
        return this;
    }

    protected void routes(Javalin app) {
        app.get("/", ctx -> page(ctx, "index.html"));
        app.get("/api/symbols", ctx -> ctx.json(Symbols.ALL));
        app.get("/api/status", ctx -> ctx.json(status()));
        app.get("/api/history", ctx -> ctx.json(state.history()));
        app.ws("/ws", ws -> {
            ws.onConnect(broadcaster::register);
            ws.onClose(broadcaster::unregister);
            ws.onError(broadcaster::unregister);
        });
    }

    static void page(Context ctx, String name) {
        try (InputStream in = WebApp.class.getResourceAsStream("/public/" + name)) {
            if (in == null) {
                ctx.status(404);
                return;
            }
            ctx.html(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** État global affiché par le dashboard. */
    public Map<String, Object> status() {
        HeartbeatMonitor hb = subscriber.heartbeats();
        SequenceTracker seq = subscriber.sequence();
        Map<String, Object> collector = new LinkedHashMap<>();
        collector.put("online", hb.isOnline());
        collector.put("msSinceLastHeartbeat", hb.millisSinceLast());
        collector.put("timeoutMs", hb.timeoutMs());
        collector.put("finnhubConnected", hb.last() != null && hb.last().wsConnected());
        collector.put("source", hb.last() == null ? null : hb.last().sourceId());
        collector.put("missedHeartbeats", hb.missedHeartbeats());
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("received", seq.received());
        flow.put("lost", seq.lost());
        flow.put("lossRatePct", seq.lossRatePct());
        flow.put("lastSeq", seq.lastSeq());
        flow.put("resets", seq.resets());
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("collector", collector);
        s.put("flow", flow);
        s.put("clients", broadcaster.clientCount());
        s.put("serverTime", System.currentTimeMillis());
        return s;
    }

    public int port() {
        return app.port();
    }

    public GatewayState state() {
        return state;
    }

    public MulticastSubscriber subscriber() {
        return subscriber;
    }

    public WsBroadcaster broadcaster() {
        return broadcaster;
    }

    @Override
    public void close() {
        if (app != null) {
            app.stop();
        }
        subscriber.close();
        broadcaster.close();
    }

    public static WebApp startDefault() throws IOException {
        return new WebApp().start(NetConfig.webBind(), NetConfig.webPort());
    }
}
