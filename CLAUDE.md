# CLAUDE.md : MarketPulse

Contexte projet à lire avant toute action. Les tâches à faire sont dans `todo.md`.

## 1. Le projet en bref

**MarketPulse** est une plateforme répartie de suivi en temps réel de 9 actions Tech et IA.
Les prix sont collectés auprès de Finnhub, diffusés en **UDP Multicast**, analysés par des serveurs **Java RMI**,
les alertes passent par **JMS (ActiveMQ)**, et tout est affiché dans un **dashboard admin sécurisé** (HTTPS).
L'infrastructure tourne sur **4 VMs Linux** (KVM/libvirt, Ubuntu Server 24.04).

C'est un projet scolaire de 2 personnes qui couvre deux matières :

- **SR (Systèmes Répartis)** : sockets UDP multicast, Java RMI, JMS, détection de pannes par heartbeat, concurrence.
- **ASR (Administration Linux)** : systemd, Nginx reverse proxy + HTTPS, UFW, Fail2ban, SSH durci, sauvegardes, logs centralisés, supervision.

Répartition : **Personne A** = Java / SR (dossier `app/`), **Personne B** = infra / ASR (dossier `infra/`).

**Coût total : 0 DT.** Tout est gratuit. Seul Finnhub demande une inscription (clé gratuite par email, sans carte bancaire).
Interdit d'ajouter une dépendance ou un service payant.

## 2. Symboles suivis (9)

| Groupe | Symboles |
|---|---|
| Tech | AAPL, MSFT, GOOGL, AMZN, META |
| IA / Puces | NVDA, AMD, INTC, TSM |

Ils sont définis une seule fois dans `app/common/config/Symbols`. Ne jamais les recopier ailleurs.

## 3. Sources de données et API

**Une seule source : Finnhub (WebSocket).**

- Site : https://finnhub.io (offre gratuite : 60 appels/min, WebSocket jusqu'à 50 symboles).
- Connexion : `wss://ws.finnhub.io?token=<FINNHUB_API_KEY>`
- Abonnement, un message par symbole : `{"type":"subscribe","symbol":"NVDA"}`
- Messages reçus : `{"type":"trade","data":[{"s":"NVDA","p":142.37,"v":1200,"t":1764261600123}]}`
  (`s` symbole, `p` prix, `v` volume, `t` horodatage en ms). Les messages `ping` sont à ignorer.
- Client WebSocket : `java.net.http.WebSocket` (JDK 17), aucune librairie externe.

**Contrainte horaire importante :** la bourse US n'est ouverte qu'environ de **15h30 à 22h (heure de Tunis)**.
Hors de ce créneau, Finnhub n'envoie aucun trade. Il n'y a **pas** de collecteur de secours, pas de Binance, pas de mode Replay.
Les tests du collecteur et la soutenance doivent avoir lieu pendant les heures de bourse. Plan B : une vidéo de la démo enregistrée la veille.

## 4. Stack (100 % gratuite)

| Besoin | Outil |
|---|---|
| Langage | Java 17 + Maven (multi-modules) |
| Messagerie | Apache ActiveMQ Classic (JMS) |
| Base de données | PostgreSQL (ticks, alertes, ordres simulés) |
| Dashboard | Javalin + Chart.js |
| Virtualisation | KVM/libvirt + image cloud Ubuntu Server 24.04 (cloud-init), 4 VMs de 1 à 1,5 Go de RAM |
| Réseau | réseau libvirt NAT « marketpulse » 10.10.0.0/24, IP fixes, pont virbr-mp (multicast entre VMs, snooping IGMP désactivé) |
| Infra et sécurité | Nginx, UFW, Fail2ban, OpenSSH, OpenSSL (certificat auto-signé) |
| Supervision | Prometheus, node_exporter, Grafana OSS, Rsyslog |
| Sauvegarde et rapports | cron, rsync, pg_dump, logrotate, mailutils (relais SMTP Gmail, mot de passe d'application) |

Si le PC manque de RAM : fusionner `vm-web` et `vm-ops` (3 VMs).

## 5. Architecture

```
API Finnhub --WebSocket--> [vm-collect] --UDP Multicast 239.1.1.1:5000--> [vm-compute] (abonné)
                                                                      \-> [vm-web]     (abonné)
[vm-web] --RMI--> [vm-compute]      [vm-compute] --JMS--> [vm-web]
logs, métriques, sauvegardes de toutes les VMs --> [vm-ops]
Admin (navigateur) --HTTPS 443--> [vm-web] (Nginx)
```

| VM | IP | Services | Ports ouverts (UFW) |
|---|---|---|---|
| vm-collect | 10.10.0.11 | Collecteur Finnhub, émetteur de heartbeats | SSH, 9100 (node_exporter) |
| vm-compute | 10.10.0.12 | Serveur Calcul RMI, Serveur Trading RMI, ActiveMQ, PostgreSQL | 1099 + 1100 (RMI, depuis vm-web seulement), 61616 (JMS), SSH, 9100 |
| vm-web | 10.10.0.13 | Web Gateway (abonné multicast), Nginx, dashboard admin Javalin | 443 (HTTPS), 80 (redirection 301), SSH, 9100 |
| vm-ops | 10.10.0.14 | Prometheus, Grafana, Rsyslog central, dépôt de sauvegardes | 3000 (Grafana, depuis vm-web via Nginx), 514 (syslog, LAN), SSH |

Groupes multicast :

- `239.1.1.1:5000` : flux de prix (ticks)
- `239.1.1.2:5001` : heartbeats du collecteur (toutes les 2 s)

Le collecteur publie **une seule fois** sur le groupe, `vm-compute` et `vm-web` s'y abonnent.

### Mapping notions du cours -> composants

| Notion | Composant | Rôle |
|---|---|---|
| Sockets UDP Multicast | Collecteur -> `239.1.1.1:5000` | Trames légères diffusées en une émission |
| Abonnés multicast | Serveur Calcul, Web Gateway | `MulticastSocket.joinGroup`, buffer circulaire par symbole |
| Java RMI (calcul) | `MarketAnalytics` sur vm-compute | Moyenne mobile, volatilité, corrélation, performance par secteur, top hausses/baisses |
| Java RMI (actions) | `TradingService` sur vm-compute | Alertes de prix, ordres d'achat/vente **simulés** |
| JMS | Topic `alerts.triggered`, queue `orders.pending` | Alertes poussées au dashboard, ordres traités en FIFO par un worker |
| Détection de pannes | Heartbeats sur `239.1.1.2:5001` | Silence de 6 s = collecteur hors ligne, signalé sur le dashboard, systemd le redémarre |
| Concurrence | `TickStore` | `ConcurrentHashMap` + verrous par symbole (lectures RMI et écritures multicast simultanées) |

### Format d'une trame UDP

Texte, une ligne, moins de 100 octets :

```
TICK|NVDA|142.37|1200|1764261600123|48211|FINNHUB
```

Champs : type, symbole, prix, volume, horodatage (ms), **numéro de séquence**, source.
UDP ne garantit pas la livraison : les abonnés détectent les paquets perdus grâce au numéro de séquence (point à expliquer au jury).
Le codec est dans `app/common/codec/TickCodec` et c'est le seul endroit qui connaît le format.

### Interfaces RMI

```java
public interface MarketAnalytics extends Remote {
    double movingAverage(String symbol, int window) throws RemoteException;
    double volatility(String symbol, int window) throws RemoteException;
    double correlation(String a, String b, int window) throws RemoteException;
    Map<String, Double> sectorPerformance() throws RemoteException; // Tech vs IA
    List<Mover> topMovers(int n) throws RemoteException;
}

public interface TradingService extends Remote {
    long createAlert(String symbol, Condition c, double threshold) throws RemoteException;
    void cancelAlert(long alertId) throws RemoteException;
    long placeOrder(Order order) throws RemoteException; // simulé, aucun vrai trading
}
```

Calculs à montrer en démo : corrélation NVDA <-> AMD (forte), NVDA <-> INTC (plus faible), performance moyenne Tech vs IA du jour.
Le registry RMI écoute sur 1099 et les objets sont exportés sur 1100 (port fixe pour le pare-feu).
Penser à `-Djava.rmi.server.hostname=10.10.0.12` sur vm-compute.

## 6. Structure du dépôt

```
marketpulse/
├── app/                              # Maven multi-modules (partie SR)
│   ├── pom.xml                       # parent Maven
│   ├── common/                       # partagé par tous
│   │   ├── model/                    # Tick, Order, Alert, Mover
│   │   ├── codec/TickCodec           # trame UDP <-> objet
│   │   ├── rmi/                      # MarketAnalytics, TradingService
│   │   └── config/                   # Symbols, NetConfig
│   ├── collector/
│   │   ├── source/FinnhubSource
│   │   ├── net/                      # MulticastPublisher, HeartbeatEmitter
│   │   └── CollectorMain
│   ├── compute/
│   │   ├── store/TickStore           # buffers circulaires thread-safe
│   │   ├── rmi/                      # MarketAnalyticsImpl, TradingServiceImpl
│   │   ├── jms/                      # AlertPublisher, OrderWorker
│   │   ├── db/PgWriter
│   │   └── ComputeMain               # registry RMI + abonné multicast
│   └── web/
│       ├── gateway/                  # MulticastSubscriber, WsBroadcaster
│       ├── api/AnalyticsController   # client RMI
│       ├── resources/public/         # HTML + Chart.js
│       └── WebMain                   # Javalin
├── infra/                            # configs et scripts (partie ASR)
│   ├── systemd/                      # 1 .service par composant
│   ├── nginx/marketpulse.conf
│   ├── ufw/                          # rules-collect.sh, rules-compute.sh...
│   ├── ssh/sshd_config.d/hardening.conf
│   ├── fail2ban/jail.local
│   ├── rsyslog/                      # client.conf, server.conf
│   ├── logrotate/marketpulse
│   ├── prometheus/prometheus.yml
│   ├── grafana/dashboard.json
│   └── scripts/
│       ├── provision.sh              # installe une VM de zéro
│       ├── deploy.sh                 # build + scp des JAR + restart
│       ├── backup.sh, restore.sh
│       └── healthcheck.sh, daily-report.sh
└── docs/                             # schéma, rapport, slides
```

Chaque module Maven produit un JAR exécutable déployé dans `/opt/marketpulse/` sur la VM concernée.

## 7. Règles de travail (à respecter)

### Général

- **Changer uniquement ce qui est demandé.** Pas de refactoring ni de nouvelle dépendance non demandés.
- Respecter la répartition : `app/` = Java (A), `infra/` = scripts et configs (B). Ne pas mélanger.
- Zéro coût : aucune API, librairie ou service payant. Pas de Binance, pas de Replay, pas de collecteur de secours.
- Le trading est **simulé** : aucun vrai ordre, aucun lien avec un broker.
- Code et commentaires en français ou en anglais, mais cohérents dans un même fichier. Noms de classes en anglais.

### Java

- Java 17, Maven. Client WebSocket via `java.net.http`, pas de lib tierce pour ça.
- Format de trame : uniquement via `TickCodec`. Tout changement de format = mise à jour du codec + de la doc.
- Les abonnés multicast vérifient le numéro de séquence et loggent les pertes.
- `TickStore` doit rester thread-safe (`ConcurrentHashMap` + verrou par symbole).
- Les ports, IPs et groupes multicast vivent dans `NetConfig` (lisibles depuis des variables d'environnement), jamais en dur dans le code métier.
- Logs sur la sortie standard / syslog (récupérés par journald puis Rsyslog), pas de fichiers de logs écrits à la main.

### Sécurité

- **Aucun secret dans le code ni dans Git** : la clé Finnhub vit dans `/etc/marketpulse/collector.env` (droits `600`, propriétaire `marketpulse`). Idem pour le mot de passe d'application Gmail et les mots de passe PostgreSQL/ActiveMQ. Ajouter `*.env` au `.gitignore`.
- Les services tournent avec l'utilisateur dédié `marketpulse`, sans shell.
- UFW : politique `deny incoming` sur chaque VM, ouvrir uniquement les ports du tableau de la section 5. RMI (1099, 1100) ouvert **uniquement depuis vm-web** (moindre privilège). Grafana (3000) ouvert uniquement depuis vm-web.
- SSH : port 2222, `PermitRootLogin no`, authentification par clés uniquement, `AllowUsers`. Attention : ouvrir 2222 dans UFW (et pas 22), et à rester cohérent dans tous les scripts (`provision.sh`, `deploy.sh`, jails Fail2ban).
- Fail2ban : jails `sshd` et `nginx-http-auth` (login du dashboard), bannissement 10 min après 5 échecs.
- HTTPS : certificat auto-signé OpenSSL, redirection 80 -> 443 (301).

### Infra

- Un fichier `.service` systemd par composant Java, `Restart=on-failure`, `RestartSec=3`, `SyslogIdentifier` explicite (ex. `mp-finnhub`).
- Chaque VM doit pouvoir être reconstruite de zéro avec `provision.sh`. Tout ce qui est fait à la main doit finir dans un script.
- Sauvegardes : cron 02:00, `pg_dump` + `tar` de `/etc` et des configs, `rsync` sur SSH vers vm-ops, rotation sur 7 jours. `restore.sh` interactif (choix d'une date).
- Logs : Rsyslog sur chaque VM vers `vm-ops:514`, un fichier par machine, `logrotate` quotidien compressé.
- Supervision : `node_exporter` sur chaque VM, Prometheus + Grafana sur vm-ops.
- Crontab de vm-compute :

```
0 2 * * *    /opt/marketpulse/scripts/backup.sh >> /var/log/mp-backup.log 2>&1
*/5 * * * *  /opt/marketpulse/scripts/healthcheck.sh
0 18 * * 1-5 /opt/marketpulse/scripts/daily-report.sh
```

- Exemple d'unité systemd (`/etc/systemd/system/mp-collector-finnhub.service`) :

```ini
[Unit]
Description=MarketPulse - collecteur Finnhub
After=network-online.target
Wants=network-online.target

[Service]
User=marketpulse
EnvironmentFile=/etc/marketpulse/collector.env
ExecStart=/usr/bin/java -jar /opt/marketpulse/collector.jar --source=finnhub
Restart=on-failure
RestartSec=3
SyslogIdentifier=mp-finnhub

[Install]
WantedBy=multi-user.target
```

## 8. Ordre de construction conseillé

`common` -> `collector` (Finnhub, créer la clé gratuite en premier) -> `web` (voir les prix bouger) -> `compute` (RMI) -> JMS (alertes et ordres).
Un flux visible dès les premières tâches motive pour la suite. Voir `todo.md` pour le détail.

## 9. Démo et soutenance

Soutenance en 3 temps : 5 min de slides (10 environ), 8 min de démo live, 2 min de bilan. Chaque notion annoncée est prouvée en démo.

Scénario de démo (8 min) :

1. Ouvrir `https://marketpulse.local` : cadenas HTTPS, login, les 9 courbes bougent (UDP Multicast).
2. Corrélation NVDA <-> AMD et performance Tech vs IA (appels RMI).
3. Alerte « NVDA dépasse X » juste au-dessus du prix : elle se déclenche dans le dashboard (JMS).
4. Ordre simulé : il passe par la queue et s'affiche comme exécuté.
5. `kill -9` du collecteur Finnhub : le dashboard le signale hors ligne après 6 s sans heartbeat, puis systemd le redémarre et les prix reprennent (`journalctl -fu`).
6. Grafana : les 4 VMs, le pic CPU du redémarrage.
7. Brute-force SSH depuis une autre machine (`hydra`) : IP bannie par Fail2ban.
8. Logs centralisés sur vm-ops, puis `restore.sh` sur la sauvegarde de la nuit.
9. Email du rapport quotidien.

Plan B : vidéo de la démo complète enregistrée la veille. Hors heures de bourse (15h30 à 22h, heure de Tunis), les courbes ne bougent pas : planifier la soutenance dans ce créneau ou projeter la vidéo.

Questions probables du jury :

- **Pourquoi UDP et pas TCP pour le flux ?** Diffusion à N abonnés en une émission, latence faible, la perte d'un tick est acceptable car le suivant arrive vite.
- **Que se passe-t-il si vm-compute tombe ?** Le flux continue, seuls les calculs et alertes sont indisponibles. Point faible à assumer (amélioration : un second serveur RMI).
- **Pourquoi RMI n'est-il ouvert que depuis vm-web ?** Principe du moindre privilège au pare-feu.
- **Et si le collecteur tombe ?** Il est détecté en 6 s par heartbeat et relancé par systemd. Il n'y a pas de collecteur de secours (point faible assumé).
