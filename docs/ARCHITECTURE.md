# MarketPulse : architecture

## 1. Vue d'ensemble (4 VMs KVM, réseau libvirt 10.10.0.0/24)

```
            Internet (NAT libvirt par l'hôte 10.10.0.1, pont virbr-mp)
                                   │
                       wss://ws.finnhub.io (trades)
                                   │
┌──────────────────────────────────▼──────────────────────────┐
│ vm-collect 10.10.0.11                                       │
│  mp-collector-finnhub : FinnhubSource -> MulticastPublisher  │
│                         HeartbeatEmitter (toutes les 2 s)    │
└───────┬───────────────────────────────────────┬─────────────┘
        │ UDP multicast 239.1.1.1:5000           │ UDP multicast 239.1.1.2:5001
        │ TICK|NVDA|142.37|1200|ts|seq|FINNHUB   │ HB|collector-finnhub|ts|seq|UP
        │ (UNE émission, deux abonnés)           │
   ┌────┴──────────────────────┐                 │
   ▼                           ▼                 ▼
┌────────────────────────────┐   ┌─────────────────────────────────────────┐
│ vm-compute 10.10.0.12      │   │ vm-web 10.10.0.13                       │
│  mp-compute                │   │  mp-web (Javalin 127.0.0.1:7070)        │
│   MulticastListener        │   │   MulticastSubscriber + SequenceTracker │
│   TickStore (verrous/sym.) │◄──┤   HeartbeatMonitor (hors ligne à 6 s)   │
│   RMI MarketAnalytics      │RMI│   AnalyticsController (client RMI)      │
│   RMI TradingService       │1099/1100 AlertListener (JMS)               │
│   AlertPublisher ──────────┼──►│   WsBroadcaster ──WebSocket──► navigateur│
│   OrderWorker (FIFO)       │JMS│  Nginx 443 (TLS) / 80 -> 301            │
│  ActiveMQ :61616           │61616 /grafana/ -> vm-ops:3000              │
│  PostgreSQL (localhost)    │   └───────────────────▲─────────────────────┘
│  cron : backup, healthcheck, rapport               │ HTTPS 443
└──────────┬─────────────────┘                       │
           │ rsync/SSH 2222 (clé restreinte rrsync)   Admin (navigateur, https://marketpulse.local)
           ▼
┌─────────────────────────────────────────────────────────────┐
│ vm-ops 10.10.0.14                                           │
│  Prometheus (127.0.0.1:9090) ◄── node_exporter :9100 des 4 VMs│
│  Grafana :3000 (accessible seulement depuis vm-web/Nginx)   │
│  Rsyslog central :514 ◄── logs des 4 VMs -> /var/log/remote/<vm>.log
│  /srv/backups/vm-compute (utilisateur mpbackup)             │
└─────────────────────────────────────────────────────────────┘
```

Diagramme équivalent (Mermaid, rendu par GitHub/GitLab) :

```mermaid
flowchart LR
  F[Finnhub WebSocket] -->|wss| C[vm-collect<br/>collecteur]
  C -->|UDP 239.1.1.1:5000 ticks| K[vm-compute<br/>TickStore, RMI, JMS, PostgreSQL]
  C -->|UDP 239.1.1.1:5000 ticks| W[vm-web<br/>gateway, Javalin, Nginx]
  C -->|UDP 239.1.1.2:5001 heartbeats| W
  W -->|RMI 1099/1100| K
  K -->|JMS topic alerts.triggered| W
  K -->|JMS queue orders.pending| K
  A[Admin navigateur] -->|HTTPS 443| W
  W -->|/grafana proxy :3000| O[vm-ops<br/>Prometheus, Grafana, Rsyslog, sauvegardes]
  C & K & W -->|syslog TCP 514| O
  O -->|scrape 9100| C & K & W
  K -->|rsync SSH 2222| O
```

## 2. Flux et protocoles

| # | Flux | Protocole | Port | Sens autorisé (UFW) |
|---|---|---|---|---|
| 1 | Trades Finnhub | WebSocket TLS | 443 sortant | sortie libre |
| 2 | Ticks | UDP multicast, TTL 1 | 239.1.1.1:5000 | vm-collect → vm-compute, vm-web |
| 3 | Heartbeats | UDP multicast, 2 s | 239.1.1.2:5001 | vm-collect → vm-web |
| 4 | Calculs, alertes, ordres | Java RMI | 1099 (registry), 1100 (objets) | vm-web → vm-compute seulement |
| 5 | Alertes déclenchées | JMS topic `alerts.triggered` | 61616 | vm-web → vm-compute seulement |
| 6 | Ordres simulés | JMS queue `orders.pending` | 61616 (local) | interne à vm-compute |
| 7 | Dashboard | HTTPS + WebSocket | 443 (80 → 301) | tous → vm-web |
| 8 | Grafana | HTTP (derrière Nginx) | 3000 | vm-web → vm-ops seulement |
| 9 | Métriques | HTTP node_exporter | 9100 | vm-ops → les 3 autres |
| 10 | Logs | syslog TCP/UDP | 514 | LAN → vm-ops |
| 11 | Sauvegardes, admin | SSH (clés) | 2222 | LAN → toutes |

## 3. Cycle de vie d'un tick

1. Finnhub pousse `{"type":"trade","data":[{"s":"NVDA","p":142.37,"v":1200,"t":…}]}`.
2. `FinnhubSource` filtre les 9 symboles et crée un `Tick` ; `MulticastPublisher` lui donne le numéro de séquence suivant,
   `TickCodec` l'encode (`TICK|NVDA|142.37|1200|…|48211|FINNHUB`, environ 44 octets) : **un seul** `send()`.
3. vm-compute : `SequenceTracker` (pertes), `TickStore.add` (verrou du symbole), `PgWriter` (file → base par lots),
   `TradingServiceImpl.onTick` (alertes → topic JMS).
4. vm-web : `SequenceTracker`, `GatewayState` (historique 1 point/s), `WsBroadcaster` (dernier prix par symbole toutes les 500 ms → navigateurs).

## 4. Détection de pannes

| Panne | Détection | Réaction |
|---|---|---|
| Collecteur tué (`kill -9`) | plus de heartbeat : hors ligne à 6 s (vm-web) | badge rouge + message WebSocket ; systemd relance après 3 s |
| WebSocket Finnhub coupée | heartbeat `DOWN` | reconnexion automatique 1 s → 60 s |
| Paquet UDP perdu | trou dans les numéros de séquence | compté, journalisé, affiché « Pertes UDP » |
| vm-compute arrêtée | erreur RMI (délai 3 s) | HTTP 503 « Calcul indisponible », le flux continue ; nouveau lookup automatique |
| Broker JMS absent | connexion failover | ordre REJECTED, alertes non publiées (journalisé), reconnexion |
| PostgreSQL absent | erreur JDBC | temps réel inchangé, écritures abandonnées et comptées, reconnexion 10 s |
| Service tombé, disque plein | healthcheck toutes les 5 min | syslog err (centralisé) + email |

## 5. Modules Maven

```
app/
├── common     modèles (Tick, Order, Alert, Mover, Heartbeat), Symbols, NetConfig, TickCodec,
│              SequenceTracker, HeartbeatMonitor, MulticastListener/Sender, interfaces RMI, MulticastProbe
├── collector  CollectorMain, source/FinnhubSource (+ FakeSource tests), net/MulticastPublisher, net/HeartbeatEmitter
├── compute    ComputeMain, ComputeServer, TradingComputeServer, store/TickStore, rmi/*Impl + Stats,
│              jms/AlertPublisher, jms/OrderWorker, db/PgWriter
└── web        WebMain, WebApp, gateway/*, api/AnalyticsController, jms/AlertListener, auth/AdminAuth,
               resources/public (index.html, login.html, assets/app.js, Chart.js embarqué)
```
