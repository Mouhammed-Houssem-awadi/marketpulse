package com.marketpulse.compute.store;

import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.model.Tick;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Buffers circulaires thread-safe, un par symbole : {@link ConcurrentHashMap} + un verrou
 * lecture/écriture PAR SYMBOLE. Le thread multicast écrit pendant que les appels RMI lisent :
 * une écriture sur NVDA ne bloque pas une lecture sur AAPL, et plusieurs lectures RMI d'un même
 * symbole se font en parallèle.
 *
 * <p>Deux anneaux par symbole : les trades bruts (moyenne mobile, volatilité) et un prix par seconde
 * sur une heure (corrélations, qui doivent aligner des symboles qui ne tradent pas au même instant).</p>
 */
public class TickStore {

    public static final int DEFAULT_RAW_CAPACITY = 5000;
    public static final int DEFAULT_SECONDS_CAPACITY = 3600;
    /** La séance est découpée selon la date à New York (bourse US). */
    private static final ZoneId MARKET_ZONE = ZoneId.of("America/New_York");

    private final Map<String, SymbolBuffer> buffers = new ConcurrentHashMap<>();
    private final int rawCapacity;
    private final int secondsCapacity;

    public TickStore() {
        this(DEFAULT_RAW_CAPACITY, DEFAULT_SECONDS_CAPACITY);
    }

    public TickStore(int rawCapacity, int secondsCapacity) {
        this.rawCapacity = rawCapacity;
        this.secondsCapacity = secondsCapacity;
        for (String s : Symbols.ALL) {
            buffers.put(s, new SymbolBuffer(rawCapacity, secondsCapacity));
        }
    }

    /** Ajoute un tick ; les symboles non suivis sont ignorés (renvoie false). */
    public boolean add(Tick t) {
        SymbolBuffer b = buffers.get(t.symbol());
        if (b == null) {
            return false;
        }
        b.add(t);
        return true;
    }

    /** Les n derniers prix bruts (du plus ancien au plus récent), moins si pas assez de données. */
    public double[] lastPrices(String symbol, int n) {
        return buffer(symbol).lastPrices(n);
    }

    /** Série « un prix par seconde » : [0] = secondes epoch, [1] = prix. */
    public Series perSecond(String symbol) {
        return buffer(symbol).perSecond();
    }

    public Tick last(String symbol) {
        return buffer(symbol).last();
    }

    /** Premier prix de la séance en cours (NaN si aucun tick). */
    public double sessionOpen(String symbol) {
        return buffer(symbol).sessionOpen();
    }

    public int size(String symbol) {
        return buffer(symbol).size();
    }

    public int rawCapacity() {
        return rawCapacity;
    }

    public int secondsCapacity() {
        return secondsCapacity;
    }

    private SymbolBuffer buffer(String symbol) {
        SymbolBuffer b = buffers.get(Symbols.require(symbol));
        return b;
    }

    /** Copie immuable d'une série temporelle alignée sur la seconde. */
    public record Series(long[] seconds, double[] prices) {
        public int size() {
            return seconds.length;
        }
    }

    /** Buffer d'un symbole, protégé par son propre verrou. */
    static final class SymbolBuffer {
        private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        private final double[] raw;
        private int rawHead;   // prochaine case à écrire
        private int rawSize;
        private final long[] secTs;
        private final double[] secPx;
        private int secHead;
        private int secSize;
        private Tick last;
        private double open = Double.NaN;
        private LocalDate openDay;

        SymbolBuffer(int rawCapacity, int secondsCapacity) {
            raw = new double[rawCapacity];
            secTs = new long[secondsCapacity];
            secPx = new double[secondsCapacity];
        }

        void add(Tick t) {
            lock.writeLock().lock();
            try {
                raw[rawHead] = t.price();
                rawHead = (rawHead + 1) % raw.length;
                rawSize = Math.min(rawSize + 1, raw.length);

                long sec = Math.floorDiv(t.timestamp(), 1000);
                int lastIdx = (secHead - 1 + secTs.length) % secTs.length;
                if (secSize > 0 && secTs[lastIdx] == sec) {
                    secPx[lastIdx] = t.price();
                } else if (secSize == 0 || sec > secTs[lastIdx]) {
                    secTs[secHead] = sec;
                    secPx[secHead] = t.price();
                    secHead = (secHead + 1) % secTs.length;
                    secSize = Math.min(secSize + 1, secTs.length);
                } // trade en retard d'une seconde ou plus : ignoré pour la série par seconde

                LocalDate day = Instant.ofEpochMilli(t.timestamp()).atZone(MARKET_ZONE).toLocalDate();
                if (openDay == null || day.isAfter(openDay)) {
                    openDay = day;
                    open = t.price();
                }
                if (last == null || t.timestamp() >= last.timestamp()) {
                    last = t;
                }
            } finally {
                lock.writeLock().unlock();
            }
        }

        double[] lastPrices(int n) {
            lock.readLock().lock();
            try {
                int k = Math.max(0, Math.min(n, rawSize));
                double[] out = new double[k];
                int start = (rawHead - k + raw.length) % raw.length;
                for (int i = 0; i < k; i++) {
                    out[i] = raw[(start + i) % raw.length];
                }
                return out;
            } finally {
                lock.readLock().unlock();
            }
        }

        Series perSecond() {
            lock.readLock().lock();
            try {
                long[] ts = new long[secSize];
                double[] px = new double[secSize];
                int start = (secHead - secSize + secTs.length) % secTs.length;
                for (int i = 0; i < secSize; i++) {
                    ts[i] = secTs[(start + i) % secTs.length];
                    px[i] = secPx[(start + i) % secTs.length];
                }
                return new Series(ts, px);
            } finally {
                lock.readLock().unlock();
            }
        }

        Tick last() {
            lock.readLock().lock();
            try {
                return last;
            } finally {
                lock.readLock().unlock();
            }
        }

        double sessionOpen() {
            lock.readLock().lock();
            try {
                return open;
            } finally {
                lock.readLock().unlock();
            }
        }

        int size() {
            lock.readLock().lock();
            try {
                return rawSize;
            } finally {
                lock.readLock().unlock();
            }
        }
    }
}
