# Réponses préparées aux questions du jury

## Pourquoi UDP (multicast) et pas TCP pour le flux ?
Une seule émission atteint tous les abonnés (vm-compute, vm-web, et d'autres sans toucher au collecteur) ; pas de
connexion à gérer par abonné ; latence minimale. Un tick perdu est acceptable : le prix suivant arrive quelques
millisecondes après et le remplace. Avec TCP, une retransmission retarderait les ticks suivants (*head-of-line
blocking*) et le collecteur devrait envoyer N copies. En contrepartie, on **mesure** les pertes grâce au numéro de
séquence de chaque trame (affiché sur le dashboard). Mesure locale : 0 perte jusqu'à 10 000 ticks/s ; le flux réel
de Finnhub pour 9 actions est de quelques dizaines à quelques centaines par seconde.

## Que se passe-t-il si vm-compute tombe ?
Le flux continue : le collecteur et vm-web ne dépendent pas de vm-compute (multicast). Le dashboard affiche
« Calcul : indisponible » (HTTP 503 après au plus 3 s grâce aux délais RMI) ; calculs, alertes et ordres sont
indisponibles. Au retour, vm-web refait le lookup RMI tout seul, les alertes actives sont rechargées depuis
PostgreSQL et les ordres en attente sont toujours dans la queue persistante d'ActiveMQ. **Point faible assumé** :
amélioration = un second serveur RMI (et un réseau de brokers) derrière un annuaire ou une élection.

## Pourquoi RMI n'est-il ouvert que depuis vm-web ?
Principe du **moindre privilège** : seul vm-web est client RMI. RMI désérialise des objets Java, c'est une surface
d'attaque connue ; inutile de l'exposer au reste du réseau. Le port des objets est fixé à 1100 (au lieu d'un port
aléatoire) pour pouvoir écrire une règle précise. Même logique pour JMS (61616), Grafana (3000, via Nginx) et node_exporter (9100, depuis vm-ops).

## Et si le collecteur tombe ?
Il n'envoie plus de heartbeat : vm-web le déclare hors ligne après 6 s (3 heartbeats manqués, ce qui tolère une perte
UDP isolée), le dashboard l'affiche, et systemd le relance (`Restart=on-failure`, 3 s). La séquence repart de 1 : les
abonnés le reconnaissent comme un redémarrage, pas comme des pertes. Mesuré : détection en 5,7 à 6 s.
**Point faible assumé** : pas de collecteur de secours (choix du projet) ; amélioration = un second collecteur en
veille qui prend le relais quand il n'entend plus les heartbeats du premier.

## Questions probables supplémentaires

**Comment garantissez-vous la cohérence du TickStore ?** `ConcurrentHashMap` (un buffer par symbole) et un verrou
lecture/écriture **par symbole** : le thread multicast écrit, les threads RMI lisent en parallèle, et les lectures
renvoient des copies. Testé avec 9 écrivains et 8 lecteurs simultanés.

**Topic ou queue : quelle différence ici ?** Topic (`alerts.triggered`) : diffusion à tous les dashboards connectés,
non persistant (une vieille alerte ne sert à rien). Queue (`orders.pending`) : chaque ordre traité une seule fois,
dans l'ordre, par un seul consommateur, persistant (un ordre n'est jamais perdu).

**Pourquoi un port fixe et `java.rmi.server.hostname` ?** Sans port fixe, RMI exporte sur un port aléatoire (impossible
à filtrer). Sans hostname, le stub peut annoncer `127.0.1.1` (le nom d'hôte dans /etc/hosts sous Ubuntu), injoignable depuis vm-web.

**Où sont les secrets ?** Dans `/etc/marketpulse/*.env` (600, propriétaire du service), jamais dans Git (seulement des
`*.env.example`). La clé Finnhub n'apparaît jamais dans les logs.

**Comment reconstruire une VM ?** `provision.sh <rôle>` puis `deploy.sh <rôle>` ; restauration de la base avec `restore.sh`.

**Pourquoi le login du dashboard n'est pas une auth_basic Nginx ?** Pour une vraie page de login (session, déconnexion).
Fail2ban lit les 401 de `POST /login` dans le journal Nginx : même protection contre la force brute.

**Hors heures de bourse ?** Finnhub n'envoie aucun trade : les courbes ne bougent pas (le badge Finnhub reste vert).
Démo pendant la séance, sinon vidéo. La source « fake » n'existe que pour les tests automatiques, jamais en production.

**Combien ça coûte ?** 0 DT : logiciels libres, offre gratuite de Finnhub, Gmail avec mot de passe d'application.
