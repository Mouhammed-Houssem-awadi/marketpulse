# Checklist de test MarketPulse (tâches 1 à 15)

Légende de la colonne « Testé » :
- **AUTO** : vérifié automatiquement sur le poste de développement (27/11/2026), résultat obtenu indiqué ;
- **CONT.** : vérifié dans un conteneur Docker (`ubuntu:24.04` avec les paquets officiels, ou image officielle de l'outil) ;
- **VM** : à tester **à la main sur les VMs** (impossible ici sans `sudo` : libvirt/KVM, systemd réel, UFW, réseau des VMs) ;
- **BOURSE** : à tester sur les VMs **pendant les heures de bourse** (15h30 à 22h, heure de Tunis).

Commandes « poste » : à lancer depuis la racine du dépôt. Les commandes `ssh vm-X` supposent `infra/scripts/ssh-keys.sh` déjà fait.

---

## Tâche 1 : module `common`

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Build et tests | `cd app && mvn -q test` | aucune sortie d'erreur, code 0 (72 tests au total, 35 dans common) | AUTO : 72/72 en 22 s |
| ☐ | Trame aller-retour | `mvn -q -pl common test -Dtest=TickCodecTest` | 22 tests verts (format exact, aller-retour, 12 trames invalides rejetées, < 100 octets) | AUTO |
| ☐ | 9 symboles, NetConfig | `mvn -q -pl common test -Dtest=NetConfigTest` | 3 tests verts | AUTO |

## Tâche 2 : collecteur Finnhub vers multicast + heartbeats

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Sans clé | `env -u FINNHUB_API_KEY java -jar app/collector/target/collector.jar; echo $?` | message « FINNHUB_API_KEY absente », code 2 | AUTO |
| ☐ | Clé invalide | `FINNHUB_API_KEY=x java -jar app/collector/target/collector.jar` | « 401 (clé FINNHUB_API_KEY invalide ?) », reconnexion 1 s, 2 s, 4 s… | AUTO |
| ☐ | Ticks sur 239.1.1.1:5000 (local) | `MP_MCAST_TTL=0 java -jar app/collector/target/collector.jar --source=fake --rate=20` + `MP_MCAST_TTL=0 java -cp app/web/target/web.jar com.marketpulse.common.tools.MulticastProbe 5` | `reçus=… perdus=0` | AUTO |
| ☐ | Vraie clé Finnhub | sur vm-collect : `journalctl -fu mp-collector-finnhub` | « Connecté à Finnhub, abonné à 9 symboles » puis « N ticks publiés (+X/min) » toutes les 60 s | AUTO sur le poste (27/11, 21h51 : connecté, 2 trades/min hors séance) ; VM + BOURSE pour le débit réel |
| ☐ | Ticks visibles entre VMs | sur vm-web : `set -a; . /etc/marketpulse/network.conf; java -cp /opt/marketpulse/web.jar com.marketpulse.common.tools.MulticastProbe 10` | `reçus` augmente, `perdus=0` ; ou `sudo tcpdump -ni enp1s0 -A udp port 5000` montre `TICK|…|FINNHUB` | BOURSE |
| ☐ | Heartbeats | sur vm-web : `sudo tcpdump -ni enp1s0 -A udp port 5001` | `HB|collector-finnhub|…|UP` toutes les 2 s | VM |

## Tâche 3 : Web Gateway + Chart.js

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Multicast → WebSocket | `mvn -q -pl web test -Dtest=GatewayTest` | vert (40 ticks reçus, 0 perte, WS « ticks », /api/history) | AUTO |
| ☐ | 9 courbes (local, fake) | lancer compute, web et collecteur fake (README §1) puis ouvrir http://127.0.0.1:7070 | 9 courbes qui bougent ; capture `docs/img/dashboard-fake.png` | AUTO (capture Chrome headless) |
| ☐ | Hors ligne après 6 s (local) | arrêter le collecteur fake | log mp-web « Collecteur HORS LIGNE : aucun heartbeat depuis 6002 ms », badge rouge | AUTO : 6002 ms |
| ☐ | 9 courbes réelles | `https://marketpulse.local` | les 9 courbes bougent, badge « Collecteur EN LIGNE », « Finnhub : connecté » | BOURSE |

## Tâche 4 : TickStore, PostgreSQL, RMI `MarketAnalytics`

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Concurrence TickStore | `mvn -q -pl compute test -Dtest=TickStoreTest` | 5 tests verts (9 écrivains + 8 lecteurs, 450 000 écritures) | AUTO |
| ☐ | Calculs sur données connues | `mvn -q -pl compute test -Dtest='StatsTest,MarketAnalyticsImplTest'` | 11 tests verts (moyenne 8,0 ; volatilité √(4e-4/3) ; Pearson 0,8 / 1 / -1) | AUTO |
| ☐ | Appel RMI à distance | `mvn -q -pl compute test -Dtest=RmiRemoteCallTest` | vert (lookup registry, appels TCP réels) | AUTO |
| ☐ | Écriture PostgreSQL | testé avec `postgres:16-alpine` en Docker | 590 ticks des 9 symboles en base | AUTO (Docker) |
| ☐ | Sur vm-compute | `sudo -u postgres psql marketpulse -c "select symbol,count(*) from ticks group by 1"` | 9 lignes, comptes qui augmentent | BOURSE |
| ☐ | RMI depuis vm-web | dashboard : tuiles « NVDA ↔ AMD », « Tech vs IA » remplies ; badge « Calcul : OK » | valeurs numériques (pas « – ») après quelques minutes de séance | BOURSE |
| ☐ | Ports RMI | sur vm-compute : `ss -tlnp | grep -E ':1099|:1100'` | les deux en écoute | VM |

## Tâche 5 : TradingService + ActiveMQ

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Alerte → topic, ordres FIFO | `mvn -q -pl compute test -Dtest=TradingJmsTest` | 7 tests verts (un seul déclenchement, FIFO sur 100 ordres, broker absent → REJECTED) | AUTO |
| ☐ | Broker réel (TCP) + authentification | testé avec `apache/activemq-classic:5.18.6` et `infra/activemq/activemq.xml` | bon mot de passe « Connecté au broker », mauvais « password is invalid » | AUTO (Docker) |
| ☐ | Bout en bout JAR + Docker | alerte TRIGGERED reçue par mp-web via JMS, ordre EXECUTED | journaux « Alerte reçue par JMS », « Ordre simulé #1 EXECUTED » | AUTO (Docker) |
| ☐ | Sur vm-compute | `systemctl status activemq` ; `journalctl -u mp-compute | grep JMS` | actif ; « Connecté au broker JMS » | VM |

## Tâche 6 : dashboard complet

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Intégration locale complète | `mvn -q -pl web test -Dtest=FullIntegrationTest` | vert : login 401/302, flux, WS, RMI, alerte JMS, ordre EXECUTED, panne compute (503, flux continue), panne collecteur (5,7 s) | AUTO |
| ☐ | Login | `https://marketpulse.local` → mauvais mot de passe puis bon | « Identifiants incorrects » (401), puis le dashboard ; « Déconnexion » renvoie au login | VM |
| ☐ | Parcours démo | étapes 1 à 4 de `docs/DEMO.md` | corrélations, Tech vs IA, top movers, alerte reçue, ordre EXECUTED | BOURSE |

## Tâche 7 : charge, pannes, rapport SR

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Charge locale | voir `docs/TESTS_SR.md` §1 | 0 perte à 1 000 et 10 000/s ; 0,87 % à 50 000/s (1re seconde) | AUTO |
| ☐ | Charge sur VMs | stopper `mp-collector-finnhub`, sonde sur vm-compute et vm-web, `java -jar /opt/marketpulse/collector.jar --source=fake --rate=1000 --duration=10` sur vm-collect (avec `set -a; . /etc/marketpulse/network.conf`) ; relancer le service ensuite | remplir le tableau de `TESTS_SR.md` | VM |
| ☐ | Panne collecteur | `./infra/scripts/test-panne-collecteur.sh` (poste) | « HORS LIGNE : aucun heartbeat depuis ~6000 ms », collecteur relancé, « EN LIGNE » | VM |
| ☐ | Panne vm-compute | `./infra/scripts/test-panne-compute.sh` (poste) | API 503, ticks reçus en hausse, retour après redémarrage | BOURSE |
| ☐ | Rapport SR | lire `docs/rapport/RAPPORT_SR.md` | partie rédigée, chiffres des VMs à ajouter | rédigé |

## Tâche 8 : VMs KVM/libvirt, réseau, multicast

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Fichiers cloud-init | `DRY_RUN=1 ./infra/kvm/create-vms.sh` | 4 seeds générés ; `cloud-init schema` et `netplan generate` valides | CONT. |
| ☐ | Création des VMs | `sudo ./infra/kvm/create-vms.sh` (hôte) | réseau `marketpulse` actif (snooping 0), 4 VMs « joignables » ; relancer = « existe déjà » ; `sudo virsh list --all` | VM |
| ☐ | Internet depuis les VMs (Docker sur l'hôte) | `ssh -p 22 mpadmin@10.10.0.11 curl -sI https://finnhub.io` | `HTTP/2 200` (sinon : règles DOCKER-USER du hook) | VM |
| ☐ | IPs fixes | sur chaque VM : `ip -4 addr show enp1s0` ; `ping -c1 10.10.0.11..14` | 10.10.0.11 à .14 ; ping OK entre toutes | VM |
| ☐ | Multicast entre VMs | `infra/scripts/test-multicast.sh recv` (compute, web) puis `send` (collect) | « TOTAL reçu : 20 » sur les deux | VM (script testé en local : 20/20) |
| ☐ | Multicast durable | refaire le test 10 min plus tard | toujours 20/20 (`cat /sys/class/net/virbr-mp/bridge/multicast_snooping` = 0 sur l'hôte) | VM |

## Tâche 9 : utilisateurs, SSH durci, provision.sh

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Config sshd | `sshd -t` et `sshd -T` (fait en conteneur) | port 2222, passwordauthentication no même avec 50-cloud-init « yes » | CONT. |
| ☐ | Provision | `sudo ./scripts/provision.sh <rôle>` sur chaque VM, puis une 2e fois | se termine par « vm-X provisionnée », 2e passage sans erreur | VM |
| ☐ | Utilisateur de service | `getent passwd marketpulse` | shell `/usr/sbin/nologin` | VM |
| ☐ | **Livrable : mot de passe refusé** | `ssh -p 2222 -o PubkeyAuthentication=no -o PreferredAuthentications=password mpadmin@10.10.0.13` | `Permission denied (publickey)` | VM |
| ☐ | Root refusé, port 22 fermé | `ssh -p 2222 root@10.10.0.13` ; `ssh -p 22 mpadmin@10.10.0.13` | refusé ; « Connection refused » ou timeout | VM |

## Tâche 10 : systemd + deploy.sh

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Syntaxe des unités | `systemd-analyze verify infra/systemd/*.service` | aucune erreur (sauf binaire ActiveMQ absent sur le poste) | AUTO (1 erreur trouvée et corrigée) |
| ☐ | Déploiement | `./infra/scripts/deploy.sh all` | « mp-… actif sur vm-… » ×3 | VM |
| ☐ | Secret | sur vm-collect : `sudo ls -l /etc/marketpulse/collector.env` | `-rw------- marketpulse marketpulse` | VM |
| ☐ | **Livrable : kill -9** | vm-collect : `journalctl -fu mp-collector-finnhub` + autre terminal `sudo kill -9 $(pgrep -f collector.jar)` | « Main process exited, status=9/KILL », « Scheduled restart job », nouveau démarrage ~3 s après | VM |
| ☐ | Provisionnement PostgreSQL | rejoué 2 fois en conteneur | idempotent, connexion `marketpulse` OK | CONT. |

## Tâche 11 : UFW

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Règles générées | `DRY_RUN=1 ./infra/ufw/rules-<vm>.sh` | identiques au tableau de `infra/ufw/README.md` | CONT. |
| ☐ | **Livrable** | sur chaque VM : `sudo ufw status numbered` | conforme à `infra/ufw/README.md`, `Default: deny (incoming)` | VM |
| ☐ | RMI limité à vm-web | depuis vm-collect : `timeout 3 bash -c '</dev/tcp/10.10.0.12/1099' && echo OUVERT || echo FERMÉ` | FERMÉ (et OUVERT depuis vm-web) | VM |
| ☐ | Grafana limité à vm-web | depuis le poste : `curl -m3 http://10.10.0.14:3000` | timeout ; mais `https://marketpulse.local/grafana/` fonctionne | VM |

## Tâche 12 : Nginx HTTPS + Fail2ban

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | nginx -t, 301, TLS, proxy | fait en conteneur avec un faux backend | `nginx -t` OK, 301, chaîne vérifiée par la racine, X-Real-IP transmis, 429 au-delà de la rafale | CONT. (1 défaut trouvé et corrigé) |
| ☐ | Filtres Fail2ban | `fail2ban-regex` (fait) | login : 6/6 lignes 401 détectées ; sshd : 5/5 lignes d'attaque | CONT. (1 défaut trouvé et corrigé) |
| ☐ | **Livrable : 301** | `curl -sI http://marketpulse.local` | `301`, `Location: https://marketpulse.local/` | VM |
| ☐ | **Livrable : cadenas** | importer `marketpulse-ca.crt` (`infra/scripts/hosts-demo.sh`), ouvrir `https://marketpulse.local` | cadenas sans avertissement | VM |
| ☐ | WebSocket via Nginx | dashboard : les courbes bougent en HTTPS | messages WS (F12 → Réseau → WS) | BOURSE |
| ☐ | **Livrable : ban SSH** | depuis une autre machine : `for i in $(seq 6); do ssh -p 2222 -o BatchMode=yes pirate@10.10.0.13; done` puis `sudo fail2ban-client status sshd` | IP dans « Banned IP list », règle `DENY` dans `ufw status` | VM |
| ☐ | Ban login dashboard | 6 mauvais logins puis `sudo fail2ban-client status nginx-http-auth` | IP bannie | VM |

## Tâche 13 : sauvegardes, Rsyslog, logrotate

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Sauvegarde + restauration | fait en conteneur (`backup.sh --local-only`, `restore.sh`) | rotation (ancienne supprimée), SHA256 OK, base 100 → 500 ticks | CONT. |
| ☐ | Clé restreinte | `./infra/scripts/backup-keys.sh` (poste) | « première sauvegarde envoyée » | VM |
| ☐ | Copie sur vm-ops | `ssh vm-ops sudo ls /srv/backups/vm-compute` | dossiers `AAAA-MM-JJ` | VM |
| ☐ | Clé limitée | sur vm-compute : `sudo ssh -p 2222 -i /root/.ssh/mp_backup_ed25519 mpbackup@10.10.0.14 id` | refusé (pas de shell, seulement rrsync) | VM |
| ☐ | Cron | `cat /etc/cron.d/marketpulse` ; le lendemain : `sudo tail /var/log/mp-backup.log` | 3 lignes ; « sauvegarde terminée » à 02:00 | VM |
| ☐ | **Livrable : restauration** | `ssh -t vm-compute sudo /opt/marketpulse/scripts/restore.sh` | menu des dates, « OUI », « base restaurée » | VM |
| ☐ | Rsyslog (config) | `rsyslogd -N1` + réception TCP/UDP réelle (fait) | fichier par hôte dans `/var/log/remote/` | CONT. |
| ☐ | **Livrable : logs des 4 VMs** | `ssh vm-ops sudo ls /var/log/remote/` | `vm-collect.log vm-compute.log vm-web.log vm-ops.log` | VM |
| ☐ | logrotate | `sudo logrotate -d /etc/logrotate.d/marketpulse` | aucune erreur | CONT. (1 défaut trouvé et corrigé) |

## Tâche 14 : Prometheus, Grafana, healthcheck, rapport

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | prometheus.yml | `promtool check config` (fait) | SUCCESS | CONT. |
| ☐ | Provisionnement Grafana | conteneur `grafana-oss:11.2.0` (fait) | dossier MarketPulse + dashboard + source Prometheus importés | CONT. |
| ☐ | Cibles Prometheus | sur vm-ops : `curl -s localhost:9090/api/v1/targets | grep -o '"health":"[a-z]*"' | sort | uniq -c` | 5 × `"health":"up"` | VM |
| ☐ | **Livrable : dashboard 4 VMs** | `https://marketpulse.local/grafana/` → « MarketPulse : les 4 VMs » | 4 VMs EN LIGNE, courbes CPU/RAM/disque/réseau | VM |
| ☐ | healthcheck | `ssh vm-web sudo /opt/marketpulse/scripts/healthcheck.sh; echo $?` | lignes `OK`, code 0 ; arrêter nginx → code 1 + ligne `mp-healthcheck` dans `/var/log/remote/vm-web.log` | VM (logique testée en conteneur) |
| ☐ | Rapport (contenu) | `sudo /opt/marketpulse/scripts/daily-report.sh --dry-run` | sections VMs, services, marché, alertes, ordres, sauvegarde | CONT. |
| ☐ | **Livrable : email reçu** | remplir `mail.env`, relancer `provision.sh compute`, puis `sudo /opt/marketpulse/scripts/daily-report.sh` | email « [MarketPulse] Rapport quotidien » reçu | VM |

## Tâche 15 : démo, vidéo, rapports

| ☐ | Vérification | Commande / action | Résultat attendu | Testé |
|---|---|---|---|---|
| ☐ | Répétition de la démo | `docs/DEMO.md`, chronomètre | 9 étapes en 8 min | BOURSE |
| ☐ | Vidéo de secours | OBS Studio, la veille | fichier vidéo lisible sur le PC de soutenance | à faire |
| ☐ | Rapports | `docs/rapport/` (plan, SR, ASR) | à assembler + captures | rédigé |
| ☐ | Slides | `docs/SLIDES.md` | 10 slides à mettre en forme | plan rédigé |
| ☐ | Questions du jury | `docs/JURY.md` | réponses relues par A et B | rédigé |

---

## Validation statique déjà faite (récapitulatif)

| Outil | Portée | Résultat |
|---|---|---|
| `mvn -q test` / `mvn package` | 4 modules | 72 tests verts, 3 JAR exécutables |
| `bash -n` | 20 scripts | OK |
| shellcheck 0.9 (paquet Ubuntu) | 20 scripts | 0 avertissement |
| `systemd-analyze verify` | 4 unités | OK (1 erreur de guillemets corrigée) |
| `sshd -t`, `nginx -t`, `fail2ban-client -t`, `rsyslogd -N1`, `logrotate -d`, `promtool` | configs rendues | OK |
| `node --check` | app.js | OK |
| Recherche d'IP/ports en dur hors NetConfig / network.conf | app + infra | seulement dans des commentaires |
