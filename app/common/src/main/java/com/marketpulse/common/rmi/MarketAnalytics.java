package com.marketpulse.common.rmi;

import com.marketpulse.common.model.Mover;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;
import java.util.Map;

/**
 * Service RMI de calcul (vm-compute). Registry sur 1099, objet exporté sur 1100.
 * Les méthodes renvoient NaN quand il n'y a pas assez de données.
 */
public interface MarketAnalytics extends Remote {

    /** Moyenne des {@code window} derniers prix. */
    double movingAverage(String symbol, int window) throws RemoteException;

    /** Écart-type (échantillon) des {@code window} derniers rendements logarithmiques, en %. */
    double volatility(String symbol, int window) throws RemoteException;

    /** Corrélation de Pearson des rendements de a et b, rééchantillonnés en intervalles de 5 s, sur {@code window} intervalles. */
    double correlation(String a, String b, int window) throws RemoteException;

    /** Variation moyenne (%) depuis le début de séance par secteur : "Tech" et "IA". */
    Map<String, Double> sectorPerformance() throws RemoteException;

    /** Les {@code n} plus fortes hausses puis les {@code n} plus fortes baisses (tri décroissant). */
    List<Mover> topMovers(int n) throws RemoteException;

    /** Dernier prix connu par symbole (ajout pour le dashboard). */
    Map<String, Double> lastPrices() throws RemoteException;
}
