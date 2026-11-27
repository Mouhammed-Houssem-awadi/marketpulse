# MarketPulse : partie Administration Systèmes et Réseaux (ASR)

*Rapport, partie B (infra / Linux). Tous les fichiers cités sont dans `infra/`.*

## 1. Objectif

Héberger l'application répartie sur 4 VMs Ubuntu Server 24.04 de façon **reproductible** (tout est scripté),
**sécurisée** (moindre privilège, aucun secret dans Git) et **exploitable** (logs centralisés, supervision,
sauvegardes, rapport quotidien), sans aucun coût.

## 2. Virtualisation et réseau

- KVM/libvirt (l'hôte est sous Linux) : 4 VMs (1 à 1,5 Go) créées **sans installation manuelle** par `kvm/create-vms.sh`
  à partir de l'image cloud officielle Ubuntu 24.04 (somme SHA-256 vérifiée) et de cloud-init (nom, IP fixe, compte
  `mpadmin` avec la clé SSH). Disques qcow2 en *overlay* sur l'image de base (quelques Go au total). `destroy-vms.sh` repart de zéro.
- Un réseau libvirt `marketpulse` en mode NAT : `10.10.0.0/24`, l'hôte en `10.10.0.1` est passerelle et DNS, une seule carte
  virtio par VM (`enp1s0`, reconnue par son adresse MAC) pour Internet ET le trafic interne.
- Deux pièges traités par un hook libvirt (`kvm/libvirt-network-hook`) : le *multicast snooping* du pont Linux, qui
  coupe les groupes 239.1.1.x au bout de quelques minutes faute de routeur IGMP (désactivé) ; et la politique
  `FORWARD DROP` de Docker sur l'hôte, qui priverait les VMs d'Internet (règles dans `DOCKER-USER`).
- IP fixes posées par netplan (`netplan/60-marketpulse.yaml`, même modèle pour cloud-init et provision.sh), avec une route `224.0.0.0/4`.
- Plan d'adressage **centralisé** : `env/network.conf` (format `VAR=valeur`) est à la fois sourcé par les scripts,
  chargé par systemd (`EnvironmentFile=`) pour les services Java, et injecté dans les modèles de configuration
  (Nginx, Prometheus, Rsyslog, Fail2ban, sshd, ActiveMQ) par `envsubst` limité aux variables `MP_*`.
- Test : `scripts/test-multicast.sh send|recv`.

## 3. Provisionnement : `scripts/provision.sh <rôle>`

Une VM se reconstruit de zéro avec une seule commande, relançable sans danger (idempotente) :
paquets → réseau → utilisateur de service → rôle (Java, PostgreSQL, ActiveMQ, Nginx, Prometheus, Grafana)
→ logs/cron → sauvegardes → SSH durci → pare-feu → Fail2ban. Il s'arrête plutôt que de démarrer avec
des secrets factices (`CHANGE_ME`), et refuse de durcir SSH s'il n'y a aucune clé autorisée (anti-blocage).

## 4. Services systemd

| Unité | VM | Points clés |
|---|---|---|
| `mp-collector-finnhub` | collect | `--source=finnhub` uniquement, `SyslogIdentifier=mp-finnhub` |
| `mp-compute` | compute | `After=postgresql activemq`, `-Djava.rmi.server.hostname=${MP_COMPUTE_HOST}` |
| `mp-web` | web | Javalin sur 127.0.0.1 seulement (Nginx devant) |
| `activemq` | compute | tarball Apache vérifié par SHA-512, mode `console` (logs dans journald) |

Toutes : `User=marketpulse` (compte système sans shell), `Restart=on-failure`, `RestartSec=3`,
`StartLimitIntervalSec=0`, `EnvironmentFile=` réseau + secret, durcissement (`NoNewPrivileges`,
`ProtectSystem=strict`, `ProtectHome`, `PrivateTmp`), mémoire JVM bornée. Le déploiement (`scripts/deploy.sh`)
compile, copie les JAR par scp, installe les unités et redémarre.
Démonstration : `kill -9` du collecteur → `journalctl -fu mp-collector-finnhub` montre la relance 3 s plus tard.

## 5. Sécurité

### 5.1 Comptes et secrets
- Admin `mpadmin` (sudo, clé ed25519) ; services sous `marketpulse` (nologin) ; `activemq` ; `mpbackup` (vm-ops, rrsync).
- Secrets dans `/etc/marketpulse/*.env` (600) : clé Finnhub, mots de passe PostgreSQL/JMS/admin/Grafana, mot de passe
  d'application Gmail. Dans Git seulement des `*.env.example` (valeurs `CHANGE_ME`), `*.env` dans `.gitignore`.

### 5.2 SSH (`ssh/sshd_config.d/hardening.conf`)
Port 2222, `PermitRootLogin no`, `AuthenticationMethods publickey`, `PasswordAuthentication no`,
`AllowUsers mpadmin mpbackup`, `MaxAuthTries 3`, pas de redirections. Installé en `10-…` pour primer sur
`50-cloud-init.conf`. Sous Ubuntu 24.04, sshd est activé par `ssh.socket` (port figé) : on repasse sur `ssh.service`.
Vérifié avec `sshd -t` / `sshd -T` : `passwordauthentication no` même si cloud-init le réactive.

### 5.3 Pare-feu UFW (`ufw/rules-<vm>.sh`)
`deny incoming` / `allow outgoing`, puis le strict nécessaire (tableau dans `ufw/README.md`) :
RMI 1099/1100 et JMS 61616 **depuis vm-web seulement**, Grafana 3000 depuis vm-web seulement, node_exporter
depuis vm-ops seulement, multicast entrant autorisé explicitement (groupe, port, émetteur), SSH 2222 depuis le LAN.
Chaque script repart de zéro (`ufw --force reset`), donc il est idempotent. `DRY_RUN=1` affiche les règles.

### 5.4 HTTPS (`nginx/`)
Petite autorité racine auto-signée (OpenSSL) qui signe le certificat du site (SAN `marketpulse.local` et IP) ;
importer la racine dans le navigateur donne le cadenas. TLS 1.2/1.3, 80 → 301 vers 443, WebSocket proxifiée,
`/grafana/` vers vm-ops, `limit_req` sur `/login`, en-têtes de sécurité, `server_tokens off`.

### 5.5 Fail2ban (`fail2ban/`)
`bantime 10m`, `findtime 10m`, `maxretry 5`, bannissement via UFW.
- `sshd` (port 2222, backend systemd, mode aggressive) sur toutes les VMs ;
- `nginx-http-auth` sur vm-web, avec le filtre `marketpulse-login` (401 sur `POST /login` dans le journal Nginx),
  car le login est un formulaire applicatif et non l'auth_basic de Nginx. Filtres validés avec `fail2ban-regex`.

## 6. Exploitation

### 6.1 Logs centralisés (`rsyslog/`)
Services Java → stdout → journald → rsyslog → **TCP** vers vm-ops:514 (file d'attente disque : rien n'est perdu si
vm-ops redémarre). Sur vm-ops : `/var/log/remote/<vm>.log`, un fichier par machine. `logrotate` quotidien compressé
(14 jours pour les logs distants, 7 pour les journaux cron).

### 6.2 Supervision (`prometheus/`, `grafana/`)
node_exporter sur les 4 VMs, Prometheus (local à vm-ops, rétention 15 j), Grafana OSS provisionné par fichiers :
dashboard versionné `grafana/dashboard.json` (état, CPU, RAM, disque, charge, réseau des 4 VMs).

### 6.3 Sauvegardes (`scripts/backup.sh`, `restore.sh`)
Cron 02:00 sur vm-compute : `pg_dump -Fc` + `tar` de `/etc` et des configs + SHA-256 ; rotation 7 jours ;
`rsync --delete` sur SSH 2222 vers vm-ops avec une clé **limitée par rrsync** au dossier de sauvegarde.
`restore.sh` est interactif (menu des dates, vérification des empreintes, confirmation, arrêt/redémarrage du service,
`pg_restore --clean`), et n'écrase jamais les configs (extraites à part pour comparaison).

### 6.4 Contrôle et rapport (`scripts/healthcheck.sh`, `daily-report.sh`, `cron/`)
- healthcheck toutes les 5 min sur chaque VM : services du rôle, UFW, disques > 90 %, ports, HTTPS ; problème →
  syslog `err` (centralisé) et email au premier échec.
- rapport à 18:00 du lundi au vendredi : VMs joignables, services, marché du jour (PostgreSQL), alertes, ordres,
  dernière sauvegarde, erreurs sur 24 h ; envoi `mail` → msmtp → relais SMTP Gmail (mot de passe d'application).

## 7. Validation

Faite dans un conteneur `ubuntu:24.04` avec les paquets officiels (mêmes versions que les VMs) et des conteneurs
officiels (ActiveMQ, Grafana, Prometheus) : shellcheck sur tous les scripts, `sshd -t`, `nginx -t` + test HTTP/HTTPS réel
(301, chaîne de certificats, en-têtes proxy, rate limit), `fail2ban-client -t` et `fail2ban-regex`, `promtool check config`,
import du dashboard Grafana, `rsyslogd -N1` + réception réelle TCP/UDP, logrotate forcé, sauvegarde + restauration
PostgreSQL, provisionnement PostgreSQL rejoué deux fois, `systemd-analyze verify`.
Reste à valider sur les VMs : voir `docs/CHECKLIST_TEST.md`.

## 8. Limites

| Limite | Amélioration |
|---|---|
| Certificat de démo (autorité locale) | Let's Encrypt avec un vrai nom de domaine |
| Secrets en clair dans des fichiers 600 | systemd-creds chiffrés ou coffre-fort (Vault) |
| Une seule copie de sauvegarde (vm-ops) | copie hors site (3-2-1) |
| Pas d'alerting Prometheus (Alertmanager) | règles d'alerte + Alertmanager vers email |
| Logs syslog en clair sur le LAN | RELP/TLS entre rsyslog |
