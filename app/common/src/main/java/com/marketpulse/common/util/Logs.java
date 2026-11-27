package com.marketpulse.common.util;

import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.Formatter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.Instant;

/**
 * Logs sur la sortie standard, une ligne par message (journald puis Rsyslog les récupèrent).
 * Aucun fichier de log écrit à la main (cf. CLAUDE.md).
 */
public final class Logs {

    private Logs() {
    }

    public static void setup() {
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
        out.setFormatter(new OneLineFormatter());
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

    /** Format : "2026-11-27 20:55:30.001 INFO    [Classe] message" (niveaux en anglais, faciles à filtrer). */
    static final class OneLineFormatter extends Formatter {
        private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

        @Override
        public String format(LogRecord r) {
            String src = r.getLoggerName() == null ? "" : r.getLoggerName();
            int dot = src.lastIndexOf('.');
            if (dot >= 0) {
                src = src.substring(dot + 1);
            }
            StringBuilder sb = new StringBuilder(160)
                    .append(TS.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(r.getMillis()), ZoneId.systemDefault())))
                    .append(' ').append(String.format("%-7s", r.getLevel().getName()))
                    .append(" [").append(src).append("] ").append(formatMessage(r)).append(System.lineSeparator());
            if (r.getThrown() != null) {
                StringWriter sw = new StringWriter();
                r.getThrown().printStackTrace(new PrintWriter(sw));
                sb.append(sw);
            }
            return sb.toString();
        }
    }
}
