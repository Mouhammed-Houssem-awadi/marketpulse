# Décisions prises (une ligne par décision)

- Fichier `CLAUDE (2).md` renommé en `CLAUDE.md` à la racine du dépôt (demandé par todo.md).
- Maven absent du poste : installé en local dans `~/.local/opt/apache-maven-3.9.9` (sur les VMs/poste : `sudo apt install maven`). JDK du poste = 21, compilation en `--release 17`.
- Package Java racine : `com.marketpulse` ; modèles en `record` Java 17 (sérialisables pour RMI).
- Format heartbeat (dans TickCodec, seul endroit qui connaît les formats) : `HB|collector-finnhub|ts|seq|UP|DOWN` ; UP/DOWN = état de la WebSocket Finnhub, utile hors heures de bourse.
- Détection de pertes : `SequenceTracker` (common) partagé par vm-compute et vm-web ; une séquence qui retombe sous 10 (ou recule de plus de 1000) = redémarrage du collecteur, pas une perte.
- Valeurs de NetConfig lues dans l'ordre : propriété système `-DMP_X` (tests), variable d'environnement `MP_X` (fichier `/etc/marketpulse/network.conf`), défaut du plan 10.10.0.0/24.
- Interface multicast choisie par `MP_MCAST_IFACE` (ex. `enp0s8`, l'interface host-only) ; sinon première interface physique avec IPv4. TTL par défaut 1 (réseau local), 0 dans les tests (rien ne sort du poste).
- Logs : java.util.logging sur stdout, une ligne, niveaux en anglais (INFO/WARNING/SEVERE) pour faciliter le filtrage par journald/rsyslog.
- Source fake : `--source=fake [--rate=N]`, avertissement en log, refusée par défaut ; marche aléatoire corrélée (NVDA/AMD forte, INTC faible) pour que les calculs aient un sens en test.
- Collecteur : code de sortie 2 si `FINNHUB_API_KEY` absente ; reconnexion WebSocket avec back-off 1 s → 60 s et chien de garde 90 s sans aucun message.
- Chart.js 4.4.6 (licence MIT) embarqué dans `web/.../public/assets/vendor/` : la démo ne dépend d'aucun CDN.
- Web Gateway : ticks « conflatés » toutes les 500 ms (dernier prix par symbole) vers les navigateurs ; historique de 300 points (1/s) en mémoire, servi par `/api/history`.
- Les pages HTML sont servies par des routes Javalin (protégeables par le login) ; seuls `/assets/*` (JS, CSS, Chart.js) sont des fichiers statiques publics.
- Les symboles sont fournis au navigateur par `/api/symbols` (pas de recopie de la liste dans le JS).
- Couleurs du dashboard : une seule teinte (bleu) pour les 9 petites courbes (small multiples, pas de légende), vert/rouge réservés aux variations et aux états, thème clair/sombre selon le système.
