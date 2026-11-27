# MarketPulse : installation pas à pas

Plateforme répartie de suivi en temps réel de 9 actions Tech et IA (Finnhub → UDP multicast → RMI / JMS → dashboard HTTPS),
sur 4 VMs Ubuntu Server 24.04. Coût : 0 DT.

Documents liés : [ARCHITECTURE.md](ARCHITECTURE.md) · [DEMO.md](DEMO.md) · [CHECKLIST_TEST.md](CHECKLIST_TEST.md) ·
[TESTS_SR.md](TESTS_SR.md) · [DECISIONS.md](DECISIONS.md) · [rapport/](rapport/) · [SLIDES.md](SLIDES.md) · [JURY.md](JURY.md)

---

## 0. Ce qu'il faut avant de commencer

| Élément | Où / comment | Gratuit |
|---|---|---|
| PC hôte, 8 Go de RAM conseillés (4 VMs = 5 Go) | sinon fusionner vm-web et vm-ops (section 9) | - |
| VirtualBox 7.x | https://www.virtualbox.org | oui |
| ISO Ubuntu Server 24.04 LTS | https://ubuntu.com/download/server | oui |
| JDK 17 + Maven sur le poste d'admin | `sudo apt install openjdk-17-jdk maven` | oui |
| Clé API Finnhub | https://finnhub.io/register (email, sans carte) | oui |
| Compte Gmail + mot de passe d'application | https://myaccount.google.com/apppasswords (validation en 2 étapes requise) | oui |

Le plan d'adressage, les ports et les groupes multicast sont **uniquement** dans `infra/env/network.conf`
(côté infra) et `app/common/.../NetConfig.java` (côté Java, mêmes noms de variables). Pour changer une IP, on modifie `network.conf`.

| VM | IP host-only | RAM | Rôle |
|---|---|---|---|
| vm-collect | 10.10.0.11 | 1 Go | collecteur Finnhub, heartbeats |
| vm-compute | 10.10.0.12 | 1,5 Go | RMI (calcul, trading), ActiveMQ, PostgreSQL, sauvegardes, rapport |
| vm-web | 10.10.0.13 | 1 Go | Web Gateway, dashboard Javalin, Nginx HTTPS |
| vm-ops | 10.10.0.14 | 1,5 Go | Prometheus, Grafana, Rsyslog central, dépôt de sauvegardes |

---

## 1. Construire et tester l'application sur le poste d'admin

```bash
git clone <dépôt> marketpulse && cd marketpulse/app
mvn -q test          # 72 tests, dont un test d'intégration local complet (≈ 30 s)
mvn -q package       # produit collector/target/collector.jar, compute/target/compute.jar, web/target/web.jar
```

Essai local sans VM et sans Finnhub (source **fake**, réservée aux tests) :

```bash
export MP_MCAST_TTL=0 MP_COMPUTE_HOST=127.0.0.1 MP_DB_URL=none MP_JMS_URL=tcp://127.0.0.1:1 \
       MP_ADMIN_PASSWORD=essai MP_COOKIE_SECURE=false
java -jar compute/target/compute.jar &
java -jar web/target/web.jar &
java -jar collector/target/collector.jar --source=fake --rate=50 &
# navigateur : http://127.0.0.1:7070  (admin / essai) ; arrêt : kill %1 %2 %3
```

---

## 2. Créer le réseau host-only et les 4 VMs (tâche 8)

```bash
cd marketpulse/infra
./virtualbox/create-vms.sh ~/Téléchargements/ubuntu-24.04-live-server-amd64.iso
```

Le script (idempotent) crée l'interface host-only `10.10.0.1/24` (sans DHCP) et les 4 VMs :
carte 1 = **NAT** (Internet : apt, Finnhub), carte 2 = **host-only** en mode promiscuité « allow-all » (multicast).
Sous Linux, si VirtualBox refuse la plage : ajouter `* 10.10.0.0/24` dans `/etc/vbox/networks.conf`.

Installer Ubuntu Server dans **chaque** VM (console VirtualBox) :

1. langue, clavier ; type d'installation « Ubuntu Server (minimized) » possible ;
2. réseau : `enp0s3` en DHCP ; `enp0s8` en **IPv4 manuelle** : sous-réseau `10.10.0.0/24`, adresse de la VM
   (ex. `10.10.0.12`), **sans passerelle ni DNS** ;
3. nom de la machine : `vm-collect`, `vm-compute`, `vm-web` ou `vm-ops` ;
4. utilisateur : `mpadmin` (nom fixé par `MP_ADMIN_SSH_USER`) avec un mot de passe ;
5. cocher **Install OpenSSH server** ; aucun snap ;
6. redémarrer, puis éjecter l'ISO.

Vérifier le multicast entre VMs (avant le pare-feu) :

```bash
# sur vm-compute et vm-web :
./infra/scripts/test-multicast.sh recv
# sur vm-collect, dans les 20 s :
./infra/scripts/test-multicast.sh send        # attendu côté récepteurs : « TOTAL reçu : 20 »
```

---

## 3. Clés SSH (tâche 9, depuis le poste d'admin)

```bash
cd marketpulse/infra
./scripts/ssh-keys.sh 22      # crée ~/.ssh/marketpulse_ed25519 et la copie sur les 4 VMs (mot de passe demandé)
```

Le script ajoute aussi des alias dans `~/.ssh/config` (`ssh vm-web`…) pointant sur le futur port **2222**.

---

## 4. Copier l'infra et renseigner les secrets

Pour chaque VM (exemple vm-compute), **avant le durcissement** (port 22) :

```bash
scp -P 22 -r ../infra mpadmin@10.10.0.12:~/
ssh -p 22 mpadmin@10.10.0.12
sudo install -d -m 750 /etc/marketpulse
```

Secrets : copier l'exemple, remplacer chaque `CHANGE_ME`, droits 600. Ces fichiers ne vont **jamais** dans Git (`*.env` est dans `.gitignore`).

| VM | Fichier | À partir de |
|---|---|---|
| vm-collect | `/etc/marketpulse/collector.env` | `infra/env/collector.env.example` (clé Finnhub) |
| vm-compute | `/etc/marketpulse/compute.env`, `/etc/marketpulse/mail.env` | `compute.env.example`, `mail.env.example` |
| vm-web | `/etc/marketpulse/web.env` | `web.env.example` (mot de passe admin du dashboard ; même compte JMS que compute) |
| vm-ops | `/etc/marketpulse/ops.env` | `ops.env.example` (mot de passe admin Grafana) |

```bash
sudo cp ~/infra/env/compute.env.example /etc/marketpulse/compute.env
sudo nano /etc/marketpulse/compute.env      # remplacer les CHANGE_ME (pas d'apostrophe)
```

`provision.sh` refuse de continuer tant qu'un `CHANGE_ME` reste (sauf `mail.env`, optionnel).

---

## 5. Provisionner les VMs (tâches 9 à 14)

Dans cet ordre : **ops**, puis **compute**, **web**, **collect** (vm-ops doit recevoir les logs, vm-compute héberger le broker).

```bash
# sur chaque VM, depuis ~/infra :
sudo ./scripts/provision.sh ops        # resp. compute, web, collect
```

`provision.sh` est idempotent (on peut le relancer). Il fait :

1. paquets de base, fuseau Africa/Tunis, nom d'hôte, `/etc/hosts` ;
2. IP fixe sur `enp0s8` + route multicast (netplan) ;
3. utilisateur de service `marketpulse` (sans shell), `/opt/marketpulse`, `/etc/marketpulse` ;
4. rôle : Java 17, PostgreSQL + ActiveMQ + email (compute), Nginx + certificat (web), Prometheus + Grafana (ops), unités systemd ;
5. Rsyslog (client ou serveur), logrotate, cron ;
6. clé de sauvegarde (compute) / dépôt `mpbackup` (ops) ;
7. **SSH durci** : port 2222, clés seulement, `PermitRootLogin no`, `AllowUsers` (refusé s'il n'y a pas de clé) ;
8. pare-feu UFW (`infra/ufw/rules-<vm>.sh`) ;
9. Fail2ban.

**Après le passage sur 2222, ne pas fermer la session** avant d'avoir testé depuis le poste : `ssh vm-compute`.
Vérifier que le mot de passe est refusé : `ssh -p 2222 -o PubkeyAuthentication=no mpadmin@10.10.0.12` → `Permission denied (publickey)`.

Autoriser la clé de sauvegarde (depuis le poste, une fois ops et compute provisionnées) :

```bash
./infra/scripts/backup-keys.sh          # installe la clé restreinte (rrsync) et lance une première sauvegarde
```

---

## 6. Déployer l'application (tâche 10, depuis le poste)

```bash
./infra/scripts/deploy.sh all           # build Maven + scp des JAR + unités + restart ; ou collect|compute|web
ssh vm-collect journalctl -fu mp-collector-finnhub     # « Connecté à Finnhub, abonné à 9 symboles »
```

Hors heures de bourse (15h30 à 22h, heure de Tunis), Finnhub n'envoie aucun trade : c'est normal que les courbes ne bougent pas.

---

## 7. Poste de démo (tâche 12)

```bash
./infra/scripts/hosts-demo.sh           # ajoute « 10.10.0.13 marketpulse.local » et récupère marketpulse-ca.crt
```

Importer `marketpulse-ca.crt` comme **autorité** dans le navigateur (instructions affichées), puis ouvrir
`https://marketpulse.local` : cadenas, page de login, 9 courbes. Grafana : `https://marketpulse.local/grafana/`.
Sous Windows : ajouter la même ligne dans `C:\Windows\System32\drivers\etc\hosts` (bloc-notes en administrateur).

---

## 8. Exploitation courante

| Action | Commande |
|---|---|
| État d'un service | `ssh vm-compute systemctl status mp-compute` |
| Logs en direct | `ssh vm-web journalctl -fu mp-web` |
| Logs centralisés | `ssh vm-ops sudo tail -f /var/log/remote/vm-collect.log` |
| Santé | `ssh vm-compute sudo /opt/marketpulse/scripts/healthcheck.sh` |
| Sauvegarde manuelle | `ssh vm-compute sudo /opt/marketpulse/scripts/backup.sh` |
| Restauration | `ssh -t vm-compute sudo /opt/marketpulse/scripts/restore.sh` |
| Rapport (sans envoi) | `ssh vm-compute sudo /opt/marketpulse/scripts/daily-report.sh --dry-run` |
| Pare-feu | `ssh vm-web sudo ufw status numbered` |
| Bannissements | `ssh vm-web sudo fail2ban-client status sshd` / `... status nginx-http-auth` |
| Débannir | `sudo fail2ban-client set sshd unbanip <ip>` |
| Tests de panne SR | `./infra/scripts/test-panne-collecteur.sh`, `./infra/scripts/test-panne-compute.sh` |
| Sonde multicast | `java -cp /opt/marketpulse/web.jar com.marketpulse.common.tools.MulticastProbe 30` (avec `set -a; . /etc/marketpulse/network.conf`) |

---

## 9. Si le PC manque de RAM : 3 VMs

Fusionner vm-web et vm-ops : dans `infra/env/network.conf`, mettre `MP_OPS_HOST` = `MP_WEB_HOST`, puis lancer
`provision.sh web` et `provision.sh ops` sur la même VM. Les règles UFW s'additionnent (relancer `rules-web.sh`
puis ajouter à la main celles de `rules-ops.sh`, car chaque script repart de zéro). Point non testé : à vérifier.

---

## 10. Dépannage

| Symptôme | Piste |
|---|---|
| Aucune courbe ne bouge | heures de bourse ? `journalctl -u mp-collector-finnhub` (401 = clé invalide) ; badge « Finnhub : déconnecté » |
| Collecteur « HORS LIGNE » alors qu'il tourne | multicast bloqué : `MP_MCAST_IFACE=enp0s8` ? règle UFW 5001 sur vm-web ? `test-multicast.sh` |
| « Calcul : indisponible » | `systemctl status mp-compute activemq postgresql` ; règle UFW 1099/1100 depuis 10.10.0.13 ; `java.rmi.server.hostname` |
| Alerte jamais reçue | mot de passe JMS identique dans compute.env et web.env ; `journalctl -u activemq` |
| Bloqué dehors en SSH | console VirtualBox → `sudo ufw disable` / `sudo fail2ban-client unban --all` |
| Grafana 502 via /grafana | `systemctl status grafana-server` sur vm-ops ; règle UFW 3000 depuis 10.10.0.13 |
