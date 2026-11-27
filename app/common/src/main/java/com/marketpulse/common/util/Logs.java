package com.marketpulse.common.util;

import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/**
 * Logs sur la sortie standard, une ligne par message (journald puis Rsyslog les récupèrent).
 * Aucun fichier de log écrit à la main (cf. CLAUDE.md).
 */
public final class Logs {

    private Logs() {
    }

    public static void setup() {
        System.setProperty("java.util.logging.SimpleFormatter.format",
                "%1$tF %1$tT.%1$tL %4$-7s [%3$s] %5$s%6$s%n");
        Logger root = Logger.getLogger("");
        for (Handler h : root.getHandlers()) {
            root.removeHandler(h);
        }
        Handler out = new ConsoleHandler() {
            {
                setOutputStream(System.out);
            }

            @Override
            public synchronized void publish(LogRecord record) {
                super.publish(record);
                flush();
            }
        };
        out.setFormatter(new SimpleFormatter());
        out.setLevel(Level.ALL);
        root.addHandler(out);
        root.setLevel(Level.INFO);
        // Bibliothèques bavardes
        Logger.getLogger("org.eclipse.jetty").setLevel(Level.WARNING);
        Logger.getLogger("org.apache.activemq").setLevel(Level.WARNING);
    }

    /** Raccourci : logger nommé d'après la classe (nom court). */
    public static Logger get(Class<?> c) {
        return Logger.getLogger(c.getSimpleName());
    }
}
