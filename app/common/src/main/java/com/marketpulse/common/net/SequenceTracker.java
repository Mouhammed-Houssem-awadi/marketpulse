package com.marketpulse.common.net;

/**
 * Détection des paquets UDP perdus grâce au numéro de séquence des trames.
 *
 * <ul>
 *   <li>seq = dernier + 1 : normal ;</li>
 *   <li>seq &gt; dernier + 1 : (seq - dernier - 1) paquets perdus ;</li>
 *   <li>seq &le; dernier, écart faible : doublon ou paquet arrivé en retard (déjà compté perdu) ;</li>
 *   <li>seq très inférieur au dernier : le collecteur a redémarré, la séquence repart de zéro.</li>
 * </ul>
 * Thread-safe (méthodes synchronisées).
 */
public class SequenceTracker {

    /** Retour de {@link #onSequence(long)}. */
    public enum Outcome { FIRST, IN_ORDER, GAP, LATE_OR_DUPLICATE, RESET }

    /** En deçà de cet écart négatif on considère un paquet en retard, au-delà un redémarrage. */
    public static final long REORDER_WINDOW = 1000;
    /** Une séquence qui repart sous cette valeur signale un redémarrage du collecteur. */
    public static final long RESTART_MAX_SEQ = 10;

    private long last = -1;
    private long received;
    private long lost;
    private long late;
    private long resets;
    private long lastGap;

    public synchronized Outcome onSequence(long seq) {
        received++;
        lastGap = 0;
        if (last < 0) {
            last = seq;
            return Outcome.FIRST;
        }
        if (seq == last + 1) {
            last = seq;
            return Outcome.IN_ORDER;
        }
        if (seq > last + 1) {
            lastGap = seq - last - 1;
            lost += lastGap;
            last = seq;
            return Outcome.GAP;
        }
        if (last - seq < REORDER_WINDOW && seq > RESTART_MAX_SEQ) {
            late++;
            if (lost > 0) {
                lost--; // il avait été compté perdu, il est finalement arrivé
            }
            return Outcome.LATE_OR_DUPLICATE;
        }
        resets++;
        last = seq;
        return Outcome.RESET;
    }

    /** Nombre de paquets du dernier trou détecté (0 si aucun). */
    public synchronized long lastGap() {
        return lastGap;
    }

    public synchronized long received() {
        return received;
    }

    public synchronized long lost() {
        return lost;
    }

    public synchronized long late() {
        return late;
    }

    public synchronized long resets() {
        return resets;
    }

    public synchronized long lastSeq() {
        return last;
    }

    /** Taux de perte en % (perdus / (reçus + perdus)). */
    public synchronized double lossRatePct() {
        long total = received + lost;
        return total == 0 ? 0.0 : 100.0 * lost / total;
    }
}
