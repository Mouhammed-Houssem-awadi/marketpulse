package com.marketpulse.web.gateway;

import com.marketpulse.common.config.Symbols;
import com.marketpulse.common.model.Tick;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * État vu par la Web Gateway : dernier tick par symbole et petit historique (1 point par seconde,
 * 300 points) pour qu'un navigateur qui se connecte voie tout de suite les courbes.
 */
public class GatewayState {

    public static final int HISTORY_POINTS = 300;
    private static final long SAMPLE_MS = 1000;

    private final Map<String, Tick> last = new ConcurrentHashMap<>();
    private final Map<String, Deque<double[]>> history = new ConcurrentHashMap<>();

    public GatewayState() {
        for (String s : Symbols.ALL) {
            history.put(s, new ArrayDeque<>());
        }
    }

    public void onTick(Tick t) {
        Deque<double[]> h = history.get(t.symbol());
        if (h == null) {
            return; // symbole non suivi
        }
        last.put(t.symbol(), t);
        long now = System.currentTimeMillis();
        synchronized (h) {
            double[] tail = h.peekLast();
            if (tail != null && now - (long) tail[0] < SAMPLE_MS) {
                tail[1] = t.price(); // même seconde : on garde le dernier prix
            } else {
                h.addLast(new double[]{now, t.price()});
                while (h.size() > HISTORY_POINTS) {
                    h.removeFirst();
                }
            }
        }
    }

    public Map<String, Tick> lastTicks() {
        return Map.copyOf(last);
    }

    /** symbole -> liste de [ts, prix]. */
    public Map<String, List<double[]>> history() {
        Map<String, List<double[]>> out = new LinkedHashMap<>();
        for (String s : Symbols.ALL) {
            Deque<double[]> h = history.get(s);
            synchronized (h) {
                List<double[]> copy = new ArrayList<>(h.size());
                for (double[] p : h) {
                    copy.add(p.clone());
                }
                out.put(s, copy);
            }
        }
        return out;
    }
}
