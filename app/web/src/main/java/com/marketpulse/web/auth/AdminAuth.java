package com.marketpulse.web.auth;

import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.util.Logs;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.UnauthorizedResponse;
import jakarta.servlet.http.HttpSession;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Login de l'administrateur (formulaire + session). Identifiants lus dans l'environnement
 * (MP_ADMIN_USER, MP_ADMIN_PASSWORD dans /etc/marketpulse/web.env, droits 600), jamais dans le code.
 *
 * <p>Un échec renvoie HTTP 401 sur POST /login : Nginx le journalise et Fail2ban bannit l'IP après
 * 5 échecs (jail nginx-http-auth).</p>
 */
public class AdminAuth {

    private static final Logger LOG = Logs.get(AdminAuth.class);
    public static final String SESSION_USER = "mp-admin";
    private static final int SESSION_TIMEOUT_S = 30 * 60;

    private final String user;
    private final byte[] passwordHash;
    /** Désactivation possible UNIQUEMENT par propriété système (tests), jamais par l'environnement. */
    private final boolean disabled = "off".equals(System.getProperty("MP_WEB_AUTH"));

    public AdminAuth() {
        this.user = NetConfig.get("MP_ADMIN_USER", "admin");
        String pwd = NetConfig.get("MP_ADMIN_PASSWORD", null);
        this.passwordHash = pwd == null ? null : sha256(pwd);
        if (pwd == null && !disabled) {
            LOG.severe("MP_ADMIN_PASSWORD absent (/etc/marketpulse/web.env) : toute connexion sera refusée");
        }
        if (disabled) {
            LOG.warning("Authentification désactivée (MP_WEB_AUTH=off, tests uniquement)");
        }
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean check(String u, String p) {
        if (passwordHash == null || u == null || p == null) {
            return false;
        }
        // comparaison en temps constant
        boolean userOk = MessageDigest.isEqual(sha256(u), sha256(user));
        boolean pwdOk = MessageDigest.isEqual(sha256(p), passwordHash);
        return userOk & pwdOk;
    }

    public static boolean isPublic(String path) {
        return path.equals("/login") || path.startsWith("/assets/") || path.equals("/favicon.ico");
    }

    public boolean isLoggedIn(Context ctx) {
        if (disabled) {
            return true;
        }
        HttpSession s = ctx.req().getSession(false);
        return s != null && s.getAttribute(SESSION_USER) != null;
    }

    /** IP réelle du client (Nginx ajoute X-Real-IP), pour les logs. */
    static String clientIp(Context ctx) {
        String ip = ctx.header("X-Real-IP");
        return ip == null || ip.isBlank() ? ctx.ip() : ip;
    }

    public void routes(Javalin app, java.util.function.Function<String, String> pageLoader) {
        app.before(ctx -> {
            if (isPublic(ctx.path()) || isLoggedIn(ctx)) {
                return;
            }
            if (ctx.path().startsWith("/api/")) {
                throw new UnauthorizedResponse("authentification requise");
            }
            ctx.redirect("/login");
            ctx.skipRemainingHandlers();
        });
        app.wsBeforeUpgrade("/ws", ctx -> {
            if (!isLoggedIn(ctx)) {
                throw new UnauthorizedResponse("authentification requise");
            }
        });
        app.get("/login", ctx -> ctx.html(pageLoader.apply("login.html").replace("{{error}}", "")));
        app.post("/login", ctx -> {
            String u = ctx.formParam("username");
            String p = ctx.formParam("password");
            if (check(u, p)) {
                HttpSession old = ctx.req().getSession(false);
                if (old != null) {
                    old.invalidate(); // nouvelle session après login (fixation de session)
                }
                HttpSession s = ctx.req().getSession(true);
                s.setAttribute(SESSION_USER, u);
                s.setMaxInactiveInterval(SESSION_TIMEOUT_S);
                LOG.info("Connexion admin réussie pour '" + u + "' depuis " + clientIp(ctx));
                ctx.redirect("/");
            } else {
                LOG.warning("Échec de connexion admin pour '" + sanitize(u) + "' depuis " + clientIp(ctx));
                ctx.status(401).html(pageLoader.apply("login.html")
                        .replace("{{error}}", "<p class=\"error\">Identifiants incorrects.</p>"));
            }
        });
        app.get("/logout", ctx -> {
            HttpSession s = ctx.req().getSession(false);
            if (s != null) {
                s.invalidate();
            }
            ctx.redirect("/login");
        });
        app.get("/api/me", ctx -> ctx.json(Map.of("authenticated", isLoggedIn(ctx))));
    }

    private static String sanitize(String s) {
        if (s == null) {
            return "";
        }
        String clean = s.replaceAll("[^A-Za-z0-9_.@-]", "?");
        return clean.length() > 40 ? clean.substring(0, 40) : clean;
    }
}
