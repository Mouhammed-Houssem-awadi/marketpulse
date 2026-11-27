package com.marketpulse.web;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.net.HeartbeatMonitor;
import com.marketpulse.common.net.SequenceTracker;
import com.marketpulse.common.util.Logs;
import com.marketpulse.web.api.AnalyticsController;
import com.marketpulse.web.api.ServiceUnavailableException;
import com.marketpulse.web.auth.AdminAuth;
import com.marketpulse.web.gateway.GatewayState;
import com.marketpulse.web.jms.AlertListener;
import com.marketpulse.web.gateway.MulticastSubscriber;
import com.marketpulse.web.gateway.WsBroadcaster;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import org.eclipse.jetty.http.HttpCookie;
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
    private final AdminAuth auth = new AdminAuth();
    private AnalyticsController analytics;
    private AlertListener alerts;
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
        analytics = new AnalyticsController();
        alerts = new AlertListener(a -> broadcaster.publish("alert", a));
        alerts.start();
        boolean secureCookie = !"false".equalsIgnoreCase(NetConfig.get("MP_COOKIE_SECURE", "true"));
        app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            config.jetty.modifyServletContextHandler(h -> {
                h.getSessionHandler().setHttpOnly(true);
                h.getSessionHandler().setSameSite(HttpCookie.SameSite.STRICT);
                // Nginx termine le TLS : le cookie doit quand même être marqué Secure
                h.getSessionHandler().getSessionCookieConfig().setSecure(secureCookie);
                h.getSessionHandler().setSecureRequestOnly(false);
            });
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
        auth.routes(app, WebApp::resource);
        app.exception(IllegalArgumentException.class, (e, ctx) ->
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", String.valueOf(e.getMessage()))));
        app.exception(ServiceUnavailableException.class, (e, ctx) ->
                ctx.status(HttpStatus.SERVICE_UNAVAILABLE).json(Map.of("error", e.getMessage())));
        app.exception(com.fasterxml.jackson.core.JacksonException.class, (e, ctx) ->
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "JSON invalide")));
        analytics.routes(app);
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
        ctx.html(resource(name));
    }

    static String resource(String name) {
        try (InputStream in = WebApp.class.getResourceAsStream("/public/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Ressource absente : " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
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
        Map<String, Object> compute = new LinkedHashMap<>();
        compute.put("available", analytics != null && analytics.available());
        compute.put("jms", alerts != null && alerts.connected());
        s.put("compute", compute);
        s.put("network", Map.of("ticks", NetConfig.tickGroup() + ":" + NetConfig.tickPort(),
                "heartbeats", NetConfig.heartbeatGroup() + ":" + NetConfig.heartbeatPort()));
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
        if (analytics != null) {
            analytics.close();
        }
        if (alerts != null) {
            alerts.close();
        }
    }

    public static WebApp startDefault() throws IOException {
        return new WebApp().start(NetConfig.webBind(), NetConfig.webPort());
    }
}
