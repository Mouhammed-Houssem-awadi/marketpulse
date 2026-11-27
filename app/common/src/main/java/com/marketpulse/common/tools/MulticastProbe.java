package com.marketpulse.common.tools;

import com.marketpulse.common.codec.TickCodec;
import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.net.MulticastListener;
import com.marketpulse.common.net.SequenceTracker;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Sonde de diagnostic : s'abonne au flux de ticks et affiche chaque seconde le débit reçu et les
 * pertes détectées par numéro de séquence. Sert au test du multicast entre VMs et au test de charge.
 *
 * <pre>java -cp web.jar com.marketpulse.common.tools.MulticastProbe [durée_s]</pre>
 */
public final class MulticastProbe {

    private MulticastProbe() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");
        int duration = args.length > 0 ? Integer.parseInt(args[0]) : 0;
        SequenceTracker seq = new SequenceTracker();
        AtomicLong bytes = new AtomicLong();
        AtomicLong lastLatency = new AtomicLong();
        try (MulticastListener l = new MulticastListener("probe", NetConfig.tickGroup(), NetConfig.tickPort(), f -> {
            Tick t = TickCodec.decode(f);
            seq.onSequence(t.seq());
            bytes.addAndGet(f.length());
            lastLatency.set(System.currentTimeMillis() - t.timestamp());
        })) {
            l.start();
            System.out.println("Écoute de " + NetConfig.tickGroup() + ":" + NetConfig.tickPort() + " ...");
            long prev = 0;
            for (int s = 1; duration == 0 || s <= duration; s++) {
                Thread.sleep(1000);
                long r = seq.received();
                System.out.printf("t=%3ds reçus=%d (+%d/s) perdus=%d (%.3f %%) hors-ordre=%d redémarrages=%d "
                                + "octets=%d dernier_seq=%d latence=%d ms%n", s, r, r - prev, seq.lost(),
                        seq.lossRatePct(), seq.late(), seq.resets(), bytes.get(), seq.lastSeq(), lastLatency.get());
                prev = r;
            }
        }
    }
}
