# Résumé du travail réalisé

## Ce qui est fait

**Partie A (app/, Java 17, Maven multi-modules) : complète et testée localement.**
- `common` : modèles (records sérialisables), `Symbols` (seule définition des 9 symboles), `NetConfig` (seule source des
  IPs/ports/groupes, lus depuis `-D`, l'environnement puis les défauts), `TickCodec` (ticks + heartbeats),
  `SequenceTracker` (pertes), `HeartbeatMonitor` (6 s), écouteur/émetteur multicast, interfaces RMI, sonde `MulticastProbe`.
- `collector` : WebSocket Finnhub en `java.net.http` (reconnexion avec back-off, chien de garde, clé jamais loggée),
  publication multicast numérotée, heartbeats 2 s, source `--source=fake` réservée aux tests (jamais par défaut).
- `compute` : TickStore (ConcurrentHashMap + verrou lecture/écriture par symbole), MarketAnalytics (moyenne mobile,
  volatilité, corrélation rééchantillonnée, secteurs, top movers), TradingService (alertes, ordres simulés), ActiveMQ
  (topic `alerts.triggered`, queue FIFO `orders.pending`), PostgreSQL asynchrone, RMI 1099/1100.
- `web` : gateway multicast, WebSocket conflatée, dashboard Chart.js (9 courbes, corrélations, Tech vs IA, top movers,
  indicateurs, alertes en direct, ordres, état du collecteur, pertes UDP), client RMI avec délais, abonné JMS, login admin.
- 72 tests automatiques dont un **test d'intégration complet** (collecteur fake → multicast → compute + broker TCP → web,
  login, RMI, alerte JMS, ordre, panne de compute, panne du collecteur détectée en 5,7 s).
- Validé aussi en processus séparés avec un vrai ActiveMQ et un vrai PostgreSQL (Docker).

**Partie B (infra/) : complète, validée statiquement et en conteneur, PAS encore exécutée sur de vraies VMs.**
- `env/network.conf` (plan d'adressage unique), `*.env.example`, création automatique des 4 VMs KVM/libvirt (image cloud + cloud-init, `DRY_RUN=1` validé), netplan, test multicast.
- `provision.sh` (VM de zéro, idempotent), `deploy.sh`, unités systemd, ActiveMQ, PostgreSQL.
- SSH durci (2222, clés, AllowUsers), UFW par VM, Nginx HTTPS (autorité locale + certificat, 301, WebSocket, /grafana),
  Fail2ban (sshd + nginx-http-auth), Rsyslog central, logrotate, sauvegarde/restauration (rrsync), cron,
  Prometheus, Grafana (dashboard versionné), healthcheck, rapport quotidien par email (msmtp + Gmail).
- Scripts de test de panne sur VMs (`test-panne-collecteur.sh`, `test-panne-compute.sh`).

**Documentation (docs/)** : README d'installation pas à pas, ARCHITECTURE, rapport (plan + parties SR et ASR rédigées),
SLIDES (plan des 10 slides), DEMO (9 étapes chronométrées), JURY, TESTS_SR, DECISIONS (~60 décisions),
PROBLEMES, CHECKLIST_TEST.

## Ce qui reste faible

1. **Rien n'a tourné sur de vraies VMs** : provision.sh, UFW, systemd réel, multicast sur le pont libvirt, Fail2ban qui bannit,
   Grafana derrière Nginx, envoi d'email. Tout est écrit avec soin et validé par morceaux, mais c'est le principal risque.
2. Finnhub réel : clé validée le 27/11/2026 à 21h51 (connexion + abonnement aux 9 symboles, 2 vrais trades reçus et publiés en multicast en 1 min, hors séance). Le débit en pleine séance reste à observer.
3. Corrélations : pertinentes seulement après quelques minutes de séance (fenêtre de 10 min en intervalles de 5 s).
4. Mot de passe admin du dashboard en clair dans `web.env` (600), pas de hachage ; pas de protection CSRF dédiée
   (SameSite=Strict + JSON obligatoire sur l'API).
5. Points faibles d'architecture assumés : un seul collecteur, un seul vm-compute, aucune source de secours.
6. Fusion à 3 VMs (vm-web + vm-ops) seulement décrite, pas outillée ni testée.
7. Tâche 15 : répétition de la démo et vidéo de secours = à faire par vous ; slides à mettre en forme à partir du plan.

## Décisions principales (détail : DECISIONS.md)

- `network.conf` commun (bash + systemd + envsubst) = même noms de variables que NetConfig.
- Format heartbeat `HB|émetteur|ts|seq|UP/DOWN` dans TickCodec ; redémarrage du collecteur ≠ pertes.
- Corrélation de Pearson sur rendements rééchantillonnés à 5 s ; ajout de `lastPrices`, `listAlerts`, `listOrders` aux interfaces RMI.
- JMS en MapMessage (pas d'ObjectMessage) ; queue persistante FIFO, topic non persistant.
- Jail Fail2ban nommée `nginx-http-auth` mais avec un filtre pour le formulaire Javalin (401 sur POST /login).
- HTTPS par une autorité racine auto-signée locale (cadenas après import), pas de HSTS.
- Email via msmtp (plus léger que Postfix) ; cron dans `/etc/cron.d/marketpulse` (root).
- Sauvegardes poussées par rsync avec une clé limitée par rrsync.

## À vérifier en priorité (dans cet ordre)

1. `cd app && mvn -q test && mvn -q package` sur ton poste (doit afficher 0 erreur).
2. Création des VMs + `test-multicast.sh` entre vm-collect et vm-web/vm-compute (si le multicast ne passe pas, rien ne marche).
3. `provision.sh` sur vm-ops puis vm-compute (le plus de pièces : PostgreSQL, ActiveMQ téléchargé, cron, msmtp).
4. Connexion SSH sur 2222 **avant** de fermer la session de provisionnement, puis le refus du mot de passe.
5. Pendant la séance : `deploy.sh all`, dashboard HTTPS avec les 9 courbes, puis `test-panne-collecteur.sh`.
