# TODO : MarketPulse

Légende : **A** = Java / Systèmes Répartis, **B** = Infra / Admin Linux.
Lire `CLAUDE.md` avant de commencer. Cocher une tâche seulement quand son **livrable démontrable** fonctionne.

Ordre conseillé : commencer par 1, 2 et 3 pour voir les prix bouger au plus tôt. Une tâche qui glisse ne bloque que celles qui en dépendent.
Le collecteur Finnhub ne se teste que pendant les heures de bourse (15h30 à 22h, heure de Tunis).

## Avant de commencer

- [ ] Créer le compte Finnhub et récupérer la clé API gratuite (A)
- [x] Créer le dépôt Git `marketpulse` avec `app/`, `infra/`, `docs/` et un `.gitignore` (`*.env`, `target/`) (A + B)
- [x] Mettre `CLAUDE.md` et `todo.md` à la racine du dépôt (A + B)

## Lane A : Java / Systèmes Répartis

- [x] **1. Module `common`** (dépend de : rien)
  - [x] Parent Maven `app/pom.xml` (Java 17) et modules `common`, `collector`, `compute`, `web`
  - [x] Modèles `Tick`, `Order`, `Alert`, `Mover`
  - [x] `Symbols` (9 symboles) et `NetConfig` (IPs, ports, groupes multicast, lus depuis l'environnement)
  - [x] `TickCodec` : trame `TICK|SYM|prix|volume|ts|seq|SOURCE`
  - [x] Interfaces RMI `MarketAnalytics` et `TradingService`
  - Livrable : trame TICK encodée et décodée en test unitaire

- [x] **2. Collecteur Finnhub vers UDP Multicast + heartbeats** (dépend de : 1)
  - [x] `FinnhubSource` : WebSocket `java.net.http`, abonnement aux 9 symboles, gestion de la reconnexion
  - [x] `MulticastPublisher` sur `239.1.1.1:5000` avec numéro de séquence
  - [x] `HeartbeatEmitter` sur `239.1.1.2:5001` toutes les 2 s
  - [x] `CollectorMain` : clé Finnhub lue depuis l'environnement (jamais dans le code)
  - Livrable : ticks visibles sur `239.1.1.1:5000`

- [x] **3. Web Gateway + Chart.js** (dépend de : 2)
  - [x] `MulticastSubscriber` avec détection des paquets perdus (numéro de séquence)
  - [x] `WsBroadcaster` : diffusion des prix aux navigateurs en WebSocket (Javalin)
  - [x] Page HTML + Chart.js avec les 9 courbes
  - [x] Écoute des heartbeats : afficher l'état du collecteur (en ligne / hors ligne après 6 s)
  - Livrable : les 9 courbes bougent dans le navigateur

- [x] **4. TickStore, PostgreSQL, serveur RMI `MarketAnalytics`** (dépend de : 2)
  - [x] `TickStore` : buffers circulaires thread-safe (`ConcurrentHashMap` + verrous par symbole)
  - [x] Abonné multicast dans `ComputeMain`
  - [x] `PgWriter` : historique des ticks en base
  - [x] `MarketAnalyticsImpl` : moyenne mobile, volatilité, corrélation, performance par secteur, top hausses/baisses
  - [x] Registry RMI 1099, objets exportés sur 1100
  - Livrable : moyenne mobile, volatilité et corrélation appelées à distance

- [x] **5. `TradingService` RMI + ActiveMQ (alertes, ordres simulés)** (dépend de : 4)
  - [x] `TradingServiceImpl` : créer / annuler une alerte, placer un ordre simulé
  - [x] `AlertPublisher` : topic `alerts.triggered`
  - [x] `OrderWorker` : queue `orders.pending`, traitement FIFO
  - [x] Stockage des alertes et ordres dans PostgreSQL
  - Livrable : alerte déclenchée, ordre traité par la queue

- [x] **6. Dashboard : alertes, ordres, calculs** (dépend de : 3, 5)
  - [x] `AnalyticsController` : client RMI vers vm-compute
  - [x] Écrans : corrélation NVDA <-> AMD, performance Tech vs IA, top movers
  - [x] Création d'alertes, passage d'ordres simulés, affichage des alertes déclenchées (JMS)
  - [x] Page de login pour l'admin
  - Livrable : parcours applicatif complet de la démo

- [x] **7. Tests de charge et de panne, rapport partie SR** (dépend de : 6)
  - [x] Test de charge sur le flux multicast
  - [x] Test de panne : `kill -9` du collecteur, mesure du délai de détection (< 6 s)
  - [x] Test : coupure de vm-compute, le flux et le dashboard continuent
  - [x] Rédiger la partie SR du rapport
  - Livrable : rapport SR rédigé, panne du collecteur testée

## Lane B : Infra / Administration Linux

- [x] **8. 4 VMs KVM/libvirt, réseau 10.10.0.0/24, test du multicast** (dépend de : rien)
  - [x] Créer `vm-collect`, `vm-compute`, `vm-web`, `vm-ops` (Ubuntu Server 24.04) sur le réseau 10.10.0.0/24
  - [x] IPs fixes : .11, .12, .13, .14
  - [x] Tester le multicast entre les VMs (pont libvirt virbr-mp)
  - Livrable : multicast reçu entre les VMs

- [x] **9. Utilisateurs, clés SSH, SSH durci, `provision.sh`** (dépend de : 8)
  - [x] Utilisateur dédié `marketpulse` sans shell, dossiers `/opt/marketpulse` et `/etc/marketpulse`
  - [x] Clés SSH, `sshd_config.d/hardening.conf` : port 2222, `PermitRootLogin no`, clés uniquement, `AllowUsers`
  - [x] `provision.sh` qui installe une VM de zéro
  - Livrable : connexion par mot de passe refusée

- [x] **10. Unités systemd + `deploy.sh`** (dépend de : 2, 9)
  - [x] Un `.service` par composant Java, `Restart=on-failure`, `SyslogIdentifier`
  - [x] Fichier `/etc/marketpulse/collector.env` en droits `600` (clé Finnhub)
  - [x] `deploy.sh` : build Maven + `scp` des JAR + restart des services
  - Livrable : `kill -9` du collecteur, redémarrage visible avec `journalctl -fu`

- [x] **11. UFW par VM** (dépend de : 10)
  - [x] `deny incoming` par défaut, un script `rules-<vm>.sh` par VM
  - [x] SSH 2222, 9100 (node_exporter) depuis vm-ops
  - [x] RMI 1099 + 1100 ouverts uniquement depuis vm-web, JMS 61616, 443 et 80 sur vm-web, 514 sur vm-ops
  - [x] Grafana 3000 ouvert uniquement depuis vm-web
  - Livrable : `ufw status numbered` conforme au tableau des ports

- [x] **12. Nginx HTTPS + Fail2ban** (dépend de : 3, 11)
  - [x] Certificat auto-signé OpenSSL
  - [x] Nginx : `/` vers le dashboard (WebSocket proxifié), `/grafana` vers vm-ops, redirection 80 vers 443 (301)
  - [x] Fail2ban : jails `sshd` et `nginx-http-auth`, bannissement 10 min après 5 échecs
  - [x] Nom `marketpulse.local` dans le fichier hosts du poste de démo
  - Livrable : cadenas, 301 sur http, IP bannie après `hydra`

- [x] **13. `backup.sh`, `restore.sh`, logrotate, Rsyslog central** (dépend de : 10)
  - [x] `backup.sh` : `pg_dump` + `tar` de `/etc` et des configs, `rsync` sur SSH vers vm-ops, rotation sur 7 jours
  - [x] `restore.sh` interactif : choix d'une date, restauration de la base
  - [x] Cron 02:00 sur vm-compute
  - [x] Rsyslog : clients sur chaque VM vers `vm-ops:514`, un fichier par machine
  - [x] `logrotate` quotidien compressé
  - Livrable : restauration d'une sauvegarde, logs des 4 VMs visibles sur vm-ops

- [x] **14. Prometheus + Grafana, `healthcheck.sh`, `daily-report.sh`** (dépend de : 10)
  - [x] `node_exporter` sur chaque VM, Prometheus + Grafana OSS sur vm-ops
  - [x] Dashboard Grafana : CPU, RAM, disque, réseau des 4 VMs (`dashboard.json` versionné)
  - [x] `healthcheck.sh` toutes les 5 min (services, disque > 90 %)
  - [x] `daily-report.sh` à 18:00 par email (relais SMTP Gmail, mot de passe d'application)
  - Livrable : dashboard des 4 VMs, email du rapport quotidien reçu

## Ensemble (A + B)

- [ ] **15. Répétition de la démo, vidéo de secours, rapports** (dépend de : 7, 12, 13, 14)
  - [ ] Répéter les 9 étapes de la démo en 8 min, pendant les heures de bourse
  - [ ] Enregistrer la vidéo de la démo complète la veille (plan B)
  - [x] Rédiger la partie ASR du rapport (B) et assembler le rapport final
  - [x] Préparer les 10 slides (titre, problème, architecture, choix techniques, trame et pertes, pannes, infra Linux, sécurité, exploitation, bilan)
  - [x] Préparer les réponses aux questions du jury (UDP vs TCP, panne de vm-compute, RMI limité à vm-web, panne du collecteur)
  - Livrable : démo de 8 min tenue, vidéo enregistrée

## Décisions et points à vérifier

- [x] Aligner le port SSH partout (2222 dans la section ASR du document, mais 22 dans le tableau des ports UFW du document)
- [ ] Vérifier que la page Grafana est joignable via Nginx sur vm-web (proxy vers `vm-ops:3000`)
- [ ] Si le PC manque de RAM : fusionner `vm-web` et `vm-ops` (3 VMs)
