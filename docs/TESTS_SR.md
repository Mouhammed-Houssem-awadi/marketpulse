# Tests de charge et de panne (partie SR, tâche 7)

Deux colonnes de résultats : **local** (mesuré automatiquement sur le poste de développement, le 27/11/2026)
et **VMs** (à remplir pendant les heures de bourse, 15h30 à 22h, heure de Tunis).

## 1. Test de charge du flux multicast

Outils :
- émetteur : `java -jar collector.jar --source=fake --rate=N --duration=10` (source fake = tests uniquement) ;
- récepteur : `java -cp web.jar com.marketpulse.common.tools.MulticastProbe 12` (débit, pertes par numéro de séquence, latence).

Procédure sur VMs : lancer la sonde sur vm-compute ET vm-web, puis l'émetteur sur vm-collect
(arrêter d'abord `mp-collector-finnhub` pour ne pas mélanger les séquences).

| Débit demandé | Débit reçu (local) | Pertes (local) | Latence (local) | Pertes vm-compute | Pertes vm-web |
|---|---|---|---|---|---|
| 1 000 ticks/s | 1 000/s | 0 (0 %) | 1-3 ms | | |
| 10 000 ticks/s | ~10 000/s | 0 (0 %) | 5-15 ms | | |
| 50 000 ticks/s | ~50 000/s | 4 355 (0,87 %), toutes dans la 1re seconde (JIT, tampon socket) | 10-40 ms | | |
| 200 000 ticks/s | ~150 000/s (limite de l'émetteur) | 0 | 30-180 ms | | |

Taille moyenne d'une trame : **44 octets** (< 100 octets exigés).
Ordre de grandeur réel : Finnhub envoie quelques dizaines à quelques centaines de trades/s pour 9 actions
en pleine séance. La marge est donc de 2 à 3 ordres de grandeur.

Limites de la mesure locale : en local le multicast passe par la pile réseau de la machine (TTL 0), sans
vrai réseau. Sur les VMs, le réseau host-only virtuel et le CPU limité (1 vCPU) feront apparaître des
pertes plus tôt : c'est ce que doit montrer la colonne VMs.

## 2. Panne du collecteur (`kill -9`)

| Mesure | Local (test automatique) | VMs (`infra/scripts/test-panne-collecteur.sh`) |
|---|---|---|
| Délai entre l'arrêt et « HORS LIGNE » | 5 661 et 5 714 ms (2 exécutions de `FullIntegrationTest`) ; 6 002 ms après le dernier heartbeat (run manuel) | |
| Relance par systemd | non testable en local | attendu : ~3 s (`RestartSec=3`) + démarrage JVM |
| Retour « EN LIGNE » | - | |

Explication : heartbeat toutes les 2 s, seuil 6 s = 3 heartbeats manqués. La détection se produit entre
4 et 6 s après le kill selon le moment du dernier heartbeat, plus au plus 250 ms (période de vérification).
Le dashboard est prévenu immédiatement par WebSocket (message `collector`).

## 3. Panne de vm-compute

| Vérification | Local (`FullIntegrationTest`, étape 7) | VMs (`infra/scripts/test-panne-compute.sh`) |
|---|---|---|
| API de calcul pendant la panne | HTTP 503 « Serveur de calcul indisponible » | |
| Flux de prix sur le dashboard | continue (compteur de ticks reçus en hausse) | |
| Retour après redémarrage | nouveau lookup RMI automatique (sonde toutes les 5 s) | |

## 4. Pertes UDP

Les deux abonnés comptent les trous de séquence (`SequenceTracker`) et les journalisent (au plus un message
par seconde) ; le dashboard affiche « Pertes UDP : perdus / reçus ». Un redémarrage du collecteur (séquence
qui repart à 1) n'est pas compté comme une perte.

## 5. Tests unitaires et d'intégration (`cd app && mvn test`)

72 tests, tous verts : codec (aller-retour, 12 trames invalides), SequenceTracker, HeartbeatMonitor (6 s),
TickStore (9 écrivains + 8 lecteurs concurrents), calculs sur données connues, RMI réel,
JMS (broker embarqué : topic, FIFO de la queue, broker absent), Web Gateway, intégration complète.
