package com.marketpulse.common.model;

/** Cycle de vie d'un ordre simulé : PENDING (dans la queue JMS) puis EXECUTED ou REJECTED. */
public enum OrderStatus { PENDING, EXECUTED, REJECTED }
