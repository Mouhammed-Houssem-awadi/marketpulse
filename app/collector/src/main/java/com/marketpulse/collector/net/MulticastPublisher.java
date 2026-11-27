package com.marketpulse.collector.net;

import com.marketpulse.common.codec.TickCodec;
import com.marketpulse.common.config.NetConfig;
import com.marketpulse.common.model.Tick;
import com.marketpulse.common.net.MulticastSender;
import com.marketpulse.common.util.Logs;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Publie chaque tick UNE SEULE FOIS sur le groupe 239.1.1.1:5000 (tous les abonnés le reçoivent).
 * Attribue un numéro de séquence croissant (à partir de 1) qui permet aux abonnés de détecter les pertes.
 */
public class MulticastPublisher implements AutoCloseable {

    private static final Logger LOG = Logs.get(MulticastPublisher.class);

    private final MulticastSender sender;
    private final AtomicLong seq = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();

    public MulticastPublisher() throws IOException {
        this(NetConfig.tickGroup(), NetConfig.tickPort());
    }

    public MulticastPublisher(String group, int port) throws IOException {
        this.sender = new MulticastSender(group, port);
        LOG.info("Publication des ticks sur " + sender.describe() + " (TTL " + NetConfig.multicastTtl() + ")");
    }

    /** Numérote, encode et envoie le tick. Synchronisé pour que l'ordre d'envoi suive la séquence. */
    public synchronized Tick publish(Tick tick) {
        Tick numbered = tick.withSeq(seq.incrementAndGet());
        try {
            sender.send(TickCodec.encodeBytes(numbered));
        } catch (IOException | RuntimeException e) {
            long n = errors.incrementAndGet();
            if (n == 1 || n % 1000 == 0) {
                LOG.warning("Échec d'envoi multicast (" + n + " erreurs) : " + e.getMessage());
            }
        }
        return numbered;
    }

    public long published() {
        return seq.get();
    }

    public long errors() {
        return errors.get();
    }

    @Override
    public void close() {
        sender.close();
    }
}
