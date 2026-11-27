package com.marketpulse.common.rmi;

import com.marketpulse.common.model.Alert;
import com.marketpulse.common.model.Condition;
import com.marketpulse.common.model.Order;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

/**
 * Service RMI d'actions (vm-compute) : alertes de prix et ordres SIMULÉS.
 * Aucun vrai trading, aucun lien avec un broker.
 */
public interface TradingService extends Remote {

    long createAlert(String symbol, Condition c, double threshold) throws RemoteException;

    void cancelAlert(long alertId) throws RemoteException;

    /** Ordre simulé : enregistré PENDING puis envoyé dans la queue JMS orders.pending. */
    long placeOrder(Order order) throws RemoteException;

    /** Alertes connues (actives, déclenchées, annulées), les plus récentes d'abord (ajout pour le dashboard). */
    List<Alert> listAlerts() throws RemoteException;

    /** Derniers ordres, les plus récents d'abord (ajout pour le dashboard). */
    List<Order> listOrders(int limit) throws RemoteException;
}
