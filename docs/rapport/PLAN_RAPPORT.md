# Plan du rapport final MarketPulse (SR + ASR)

Volume visé : 20 à 25 pages. Parties rédigées : `RAPPORT_SR.md` (A) et `RAPPORT_ASR.md` (B), à assembler.

1. **Introduction** (1 p.) : contexte, objectifs, 9 actions suivies, contrainte « 0 DT », répartition A/B.
2. **Cahier des charges et choix** (2 p.) : besoins fonctionnels (temps réel, calculs, alertes, ordres simulés, admin
   sécurisé) et non fonctionnels (pannes, sécurité, exploitation) ; tableau des choix techniques et alternatives écartées
   (TCP vs UDP, REST vs RMI, Kafka vs ActiveMQ, Binance/Replay exclus).
3. **Architecture générale** (2 p.) : schéma des 4 VMs, flux et ports (`docs/ARCHITECTURE.md`), mapping notions du cours → composants.
4. **Partie SR** (8 p., `RAPPORT_SR.md`)
   4.1 Collecte WebSocket Finnhub · 4.2 UDP multicast, format de trame, pertes par séquence · 4.3 Heartbeats et détection
   de pannes · 4.4 Concurrence (TickStore) · 4.5 RMI (interfaces, port fixe, hostname, timeouts) · 4.6 JMS (topic vs
   queue, FIFO, persistance) · 4.7 Persistance · 4.8 Tests (unitaires, intégration, charge, pannes) et résultats chiffrés.
5. **Partie ASR** (7 p., `RAPPORT_ASR.md`)
   5.1 Virtualisation et réseau · 5.2 Provisionnement · 5.3 systemd · 5.4 Sécurité (comptes, secrets, SSH, UFW, HTTPS,
   Fail2ban) · 5.5 Exploitation (logs, supervision, sauvegardes, rapport) · 5.6 Validation.
6. **Démonstration** (1 p.) : les 9 étapes et ce que chacune prouve (`docs/DEMO.md`), captures d'écran.
7. **Bilan** (2 p.) : réalisé / non réalisé, points faibles assumés (collecteur unique, vm-compute unique, heures de bourse),
   améliorations, difficultés rencontrées, répartition du travail.
8. **Annexes** : arborescence du dépôt, `network.conf`, extraits de configuration, résultats `ufw status`, journal des
   décisions (`docs/DECISIONS.md`), checklist de tests.

Captures à prendre pendant les heures de bourse : dashboard (9 courbes, corrélations), alerte déclenchée, ordre exécuté,
badge « HORS LIGNE », Grafana (pic CPU), `fail2ban-client status`, `ufw status numbered`, `/var/log/remote/`, email du rapport.
