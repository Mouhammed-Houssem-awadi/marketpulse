# MarketPulse : partie Systèmes Répartis (SR)

*Rapport, partie A (Java / SR). La partie ASR est dans `RAPPORT_ASR.md`, le plan global dans `PLAN_RAPPORT.md`.*

## 1. Objectif

Suivre en temps réel 9 actions Tech et IA (AAPL, MSFT, GOOGL, AMZN, META, NVDA, AMD, INTC, TSM) avec une
architecture répartie sur 4 machines : collecte, diffusion, calcul, présentation. Chaque mécanisme vu en
cours (sockets UDP multicast, RMI, JMS, détection de pannes, concurrence) a un rôle réel dans le système.

## 2. Architecture logicielle

```
Finnhub --WebSocket wss--> [collector] --UDP multicast 239.1.1.1:5000--> [compute]  TickStore, RMI, JMS, PostgreSQL
                                 |                                   \-> [web]      gateway, dashboard
                                 +--heartbeats 239.1.1.2:5001 (2 s)--> [web]
[web] --RMI (1099/1100)--> [compute]          [compute] --JMS topic alerts.triggered--> [web]
                                              [compute] --JMS queue orders.pending--> worker (compute)
```

Projet Maven multi-modules (Java 17) :

| Module | Rôle | Classes principales |
|---|---|---|
| `common` | partagé | `Tick`, `Order`, `Alert`, `Mover`, `Symbols`, `NetConfig`, `TickCodec`, `SequenceTracker`, `HeartbeatMonitor`, interfaces RMI |
| `collector` | vm-collect | `FinnhubSource` (java.net.http.WebSocket), `MulticastPublisher`, `HeartbeatEmitter` |
| `compute` | vm-compute | `TickStore`, `MarketAnalyticsImpl`, `TradingServiceImpl`, `AlertPublisher`, `OrderWorker`, `PgWriter` |
| `web` | vm-web | `MulticastSubscriber`, `WsBroadcaster`, `AnalyticsController` (client RMI), `AlertListener` (JMS), `AdminAuth` |

## 3. Collecte : WebSocket Finnhub

- Client `java.net.http.WebSocket` du JDK 17 (aucune librairie), URL `wss://ws.finnhub.io?token=…`, un message
  `subscribe` par symbole. Les messages `trade` sont décodés (Jackson), les `ping` ignorés.
- Robustesse : reconnexion avec back-off exponentiel (1 s → 60 s), chien de garde (90 s sans aucun message
  = connexion morte). La clé vient de la variable `FINNHUB_API_KEY` (fichier `/etc/marketpulse/collector.env`,
  droits 600) et n'apparaît jamais dans les logs.
- Limite assumée : une seule source et pas de collecteur de secours ; hors séance (15h30-22h à Tunis), aucun trade.

## 4. Diffusion : UDP multicast

### 4.1 Pourquoi UDP multicast
Une seule émission atteint N abonnés (vm-compute et vm-web, et d'autres sans modifier le collecteur).
La latence est faible, sans connexion ni accusé de réception. Perdre un tick est acceptable : le suivant
arrive quelques millisecondes plus tard et remplace la valeur. TCP imposerait une connexion par abonné et
retarderait les ticks récents derrière une retransmission (*head-of-line blocking*).

### 4.2 Format de trame (`TickCodec`, seul endroit qui le connaît)
```
TICK|NVDA|142.37|1200|1764261600123|48211|FINNHUB     type|symbole|prix|volume|ts ms|séquence|source
HB|collector-finnhub|1764261600123|42|UP              type|émetteur|ts ms|séquence|état WebSocket
```
Texte ASCII lisible avec `tcpdump -A`, en moyenne 44 octets (< 100). Le décodage rejette tout le reste
(nombre de champs, nombres, symbole, taille).

### 4.3 Détection des pertes par numéro de séquence
Le collecteur numérote chaque trame (1, 2, 3…). Chaque abonné tient un `SequenceTracker` :
- `seq = dernier + 1` : normal ;
- `seq > dernier + 1` : `seq − dernier − 1` trames perdues (comptées, journalisées, affichées) ;
- `seq ≤ dernier` : doublon ou arrivée en retard (une perte comptée est alors annulée) ;
- séquence qui repart à 1 : redémarrage du collecteur, pas une perte.

UDP ne garantit ni la livraison ni l'ordre : on ne corrige pas, on **mesure**. C'est le compromis voulu.

### 4.4 Réglages réseau
TTL 1 (le flux ne quitte pas le réseau des VMs), interface choisie explicitement (`MP_MCAST_IFACE=enp1s0`,
sinon le système peut choisir une autre interface), IPv4 forcé. Les adresses, ports et groupes ne sont que dans
`NetConfig` (lu depuis l'environnement).

## 5. Détection de pannes par heartbeat

Le collecteur émet `HB|…` toutes les 2 s sur 239.1.1.2:5001 (thread séparé : un collecteur bloqué ou tué
s'arrête de battre). vm-web (`HeartbeatMonitor`) déclare le collecteur **hors ligne après 6 s sans heartbeat**
(3 battements manqués : on tolère une perte UDP isolée sans fausse alarme). Le changement d'état est journalisé
et poussé au dashboard ; systemd relance le collecteur (`Restart=on-failure`, `RestartSec=3`).
Le heartbeat transporte aussi l'état de la WebSocket Finnhub : on distingue « collecteur mort » et
« collecteur vivant mais Finnhub déconnecté ».
Mesure : détection 5,7 s après l'arrêt en test d'intégration, 6 002 ms après le dernier heartbeat en exécution réelle.

## 6. Concurrence : `TickStore`

Le thread multicast écrit pendant que les threads RMI (un par appel client) lisent. Structure :
`ConcurrentHashMap<symbole, SymbolBuffer>` et un `ReentrantReadWriteLock` **par symbole**.
- Une écriture sur NVDA ne bloque pas une lecture sur AAPL (granularité fine).
- Plusieurs lectures RMI d'un même symbole avancent en parallèle (verrou en lecture partagé).
- Les lectures renvoient des **copies** : aucun calcul ne voit un buffer à moitié modifié.
Chaque symbole a deux buffers circulaires : 5 000 trades bruts et un prix par seconde sur une heure.
Test : 9 écrivains et 8 lecteurs simultanés, 450 000 écritures, invariants vérifiés (séries strictement croissantes).

## 7. Java RMI

- `MarketAnalytics` : moyenne mobile, volatilité (écart-type des rendements log), corrélation de Pearson,
  performance par secteur (Tech vs IA), top hausses/baisses. `TradingService` : alertes et ordres simulés.
- Registry sur 1099, objets exportés sur le **port fixe 1100** (`UnicastRemoteObject.exportObject(obj, 1100)`)
  pour pouvoir écrire une règle de pare-feu précise (sinon le port est aléatoire).
  `java.rmi.server.hostname=10.10.0.12` pour que les stubs annoncent la bonne IP (et non `127.0.1.1`).
- Corrélation : deux actions ne tradent jamais au même instant. On rééchantillonne en intervalles de 5 s
  (dernier prix, report si vide), puis on corrèle les rendements. Résultat sur données de test :
  NVDA↔AMD 0,93, NVDA↔INTC 0,72.
- Côté client (vm-web), les sockets RMI ont un délai de 3 s. En cas d'erreur, le stub est oublié et un
  nouveau lookup est fait : le dashboard survit au redémarrage de vm-compute (HTTP 503 entre-temps).
- Erreurs métier (symbole inconnu, fenêtre invalide) : `IllegalArgumentException` propagée par RMI → HTTP 400.

## 8. JMS (ActiveMQ Classic)

| Destination | Type | Producteur → consommateur | Choix |
|---|---|---|---|
| `alerts.triggered` | topic (pub/sub) | TradingService → tous les dashboards | non persistant, TTL 60 s : une vieille alerte ne sert plus |
| `orders.pending` | queue (point à point) | TradingService → OrderWorker | persistante, 1 consommateur, CLIENT_ACKNOWLEDGE = FIFO, rien n'est perdu |

Une alerte se déclenche une seule fois (remplacement atomique `ConcurrentHashMap.replace`). Un ordre est
**simulé** : exécuté au dernier prix reçu, jamais envoyé à un broker. Messages `MapMessage` uniquement
(pas d'`ObjectMessage`, donc pas de désérialisation d'objets arbitraires). Transport `failover` :
reconnexion automatique, envoi abandonné après 3 s (l'ordre passe REJECTED plutôt que de bloquer l'appel RMI).

## 9. Persistance

`PgWriter` écrit ticks, alertes et ordres dans PostgreSQL par lots (file asynchrone, une écriture par seconde).
Si la base tombe, le temps réel continue (éléments comptés comme abandonnés, reconnexion toutes les 10 s).
Au redémarrage, les alertes actives et les compteurs d'ids sont relus.

## 10. Tests et résultats

Voir `docs/TESTS_SR.md`. 72 tests automatiques (`mvn test`), dont un test d'intégration complet en local.
Charge locale : 0 perte jusqu'à 10 000 ticks/s, 0,87 % à 50 000/s pendant le démarrage. Le flux réel est
bien plus faible. Les mesures sur VMs sont à compléter pendant les heures de bourse.

## 11. Limites et améliorations

| Limite | Conséquence | Amélioration possible |
|---|---|---|
| Un seul collecteur, une seule source | panne = plus de prix (détectée en 6 s, relance systemd) | second collecteur en veille élu par heartbeat |
| Un seul vm-compute | calculs, alertes, ordres indisponibles pendant la panne ; le flux continue | second serveur RMI, broker en réseau de brokers |
| UDP sans retransmission | pertes mesurées mais non corrigées | demande de rattrapage sur un canal TCP (NAK) |
| Corrélation sur une fenêtre courte | sensible au bruit en début de séance | fenêtre plus longue, données historiques Finnhub REST |
| Secrets en clair dans des .env (600) | protégés par les droits Unix seulement | coffre-fort (Vault) ou credentials systemd chiffrés |
