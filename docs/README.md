# MarketPulse : installation pas à pas

Plateforme répartie de suivi en temps réel de 9 actions Tech et IA (Finnhub → UDP multicast → RMI / JMS → dashboard HTTPS),
sur 4 VMs Ubuntu Server 24.04. Coût : 0 DT.

Documents liés : [ARCHITECTURE.md](ARCHITECTURE.md) · [DEMO.md](DEMO.md) · [CHECKLIST_TEST.md](CHECKLIST_TEST.md) ·
[TESTS_SR.md](TESTS_SR.md) · [DECISIONS.md](DECISIONS.md) · [rapport/](rapport/) · [SLIDES.md](SLIDES.md) · [JURY.md](JURY.md)

---

## 0. Ce qu'il faut avant de commencer

| Élément | Où / comment | Gratuit |
|---|---|---|
| PC hôte **Linux** avec KVM (`ls /dev/kvm`), 8 Go de RAM conseillés (4 VMs = 5 Go), ~10 Go de disque libre | sinon fusionner vm-web et vm-ops (section 9) | - |
| KVM/libvirt | `sudo apt install qemu-system-x86 qemu-utils libvirt-daemon-system virtinst genisoimage` | oui |
| Image cloud Ubuntu 24.04 (~600 Mo) | téléchargée et vérifiée automatiquement par `create-vms.sh` | oui |
| JDK 17 + Maven sur le poste d'admin | `sudo apt install openjdk-17-jdk maven` | oui |
| Clé API Finnhub | https://finnhub.io/register (email, sans carte) | oui |
| Compte Gmail + mot de passe d'application | https://myaccount.google.com/apppasswords (validation en 2 étapes requise) | oui |

Le plan d'adressage, les ports et les groupes multicast sont **uniquement** dans `infra/env/network.conf`
(côté infra) et `app/common/.../NetConfig.java` (côté Java, mêmes noms de variables). Pour changer une IP, on modifie `network.conf`.

| VM | IP (réseau libvirt `marketpulse`) | RAM | Rôle |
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

## 2. Créer le réseau et les 4 VMs KVM (tâche 8)

Une seule fois, installer KVM/libvirt sur le PC :

```bash
sudo apt install qemu-system-x86 qemu-utils libvirt-daemon-system virtinst genisoimage
```

Puis, depuis la racine du dépôt :

```bash
DRY_RUN=1 ./infra/kvm/create-vms.sh     # facultatif : montre ce qui sera fait, sans rien créer
sudo ./infra/kvm/create-vms.sh           # ≈ 3 min : réseau, image cloud, 4 VMs, attente de SSH
sudo virsh list --all                    # vm-collect, vm-compute, vm-web, vm-ops : « en cours d'exécution »
```

Le script (idempotent) :
1. crée la clé `~/.ssh/marketpulse_ed25519` (si absente) et les alias `vm-*` dans `~/.ssh/config` (port 2222, pour après le durcissement) ;
2. crée le réseau libvirt **`marketpulse`** : `10.10.0.0/24`, NAT vers Internet, pont `virbr-mp`, ton PC en `10.10.0.1`, sans DHCP ;
3. installe le hook `/etc/libvirt/hooks/network`, qui désactive le *multicast snooping* du pont (sinon le multicast
   s'arrête au bout de quelques minutes) et autorise le pont dans la chaîne `DOCKER-USER` (sinon Docker coupe Internet aux VMs) ;
4. télécharge et vérifie l'image cloud Ubuntu 24.04, puis crée 4 disques *overlay* de 12 Go (seules les différences occupent de la place) ;
5. démarre chaque VM avec cloud-init : nom d'hôte, IP fixe sur `enp1s0`, utilisateur **`mpadmin`** avec ta clé SSH, sudo.
   **Aucune installation manuelle d'Ubuntu.**

Console de secours (si SSH ou le pare-feu te bloque) : recréer avec un mot de passe de console,
`sudo MP_CONSOLE_PASSWORD='...' ./infra/kvm/create-vms.sh` (VMs neuves seulement), puis `sudo virsh console vm-web` (sortie : `Ctrl+]`).
Tout supprimer pour repartir de zéro : `sudo ./infra/kvm/destroy-vms.sh` (ajouter `--all` pour le réseau et l'image).

Vérifier le multicast entre VMs (avant le pare-feu), après avoir copié `infra/` (section 4) :

```bash
# sur vm-compute et vm-web :
./infra/scripts/test-multicast.sh recv
# sur vm-collect, dans les 20 s :
./infra/scripts/test-multicast.sh send        # attendu côté récepteurs : « TOTAL reçu : 20 »
```

---

## 3. Clés SSH (tâche 9)

Rien à faire : la clé `~/.ssh/marketpulse_ed25519` a été injectée par cloud-init. Test :

```bash
ssh -p 22 -i ~/.ssh/marketpulse_ed25519 mpadmin@10.10.0.12 hostname      # vm-compute
```

(`infra/scripts/ssh-keys.sh` ne sert que pour une VM installée à la main.)

---

## 4. Copier l'infra et renseigner les secrets

Pour chaque VM (exemple vm-compute), **avant le durcissement** (port 22) :

```bash
K=~/.ssh/marketpulse_ed25519
scp -P 22 -i $K -r infra mpadmin@10.10.0.12:~/
ssh -p 22 -i $K mpadmin@10.10.0.12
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
2. IP fixe sur `enp1s0` (passerelle et DNS = 10.10.0.1) + route multicast (netplan) ; cloud-init ne gère plus le réseau ensuite ;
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
| Collecteur « HORS LIGNE » alors qu'il tourne | multicast bloqué : `MP_MCAST_IFACE=enp1s0` ? règle UFW 5001 sur vm-web ? sur l'hôte `cat /sys/class/net/virbr-mp/bridge/multicast_snooping` doit valoir 0 (`sudo /etc/libvirt/hooks/network marketpulse started`) ; `test-multicast.sh` |
| « Calcul : indisponible » | `systemctl status mp-compute activemq postgresql` ; règle UFW 1099/1100 depuis 10.10.0.13 ; `java.rmi.server.hostname` |
| Alerte jamais reçue | mot de passe JMS identique dans compute.env et web.env ; `journalctl -u activemq` |
| Bloqué dehors en SSH | `sudo virsh console vm-<rôle>` (si `MP_CONSOLE_PASSWORD` a été donné) → `sudo ufw disable` / `sudo fail2ban-client unban --all` |
| Les VMs n'ont pas Internet | Docker sur l'hôte : `sudo iptables -S DOCKER-USER` doit contenir `-i virbr-mp -j ACCEPT` (relancer le hook ci-dessus) ; `sudo virsh net-list` : `marketpulse` actif |
| Une VM n'a pas d'IP | `sudo virsh console vm-<rôle>` puis `ip a` ; seed cloud-init : `sudo virsh domblklist vm-<rôle>` |
| Grafana 502 via /grafana | `systemctl status grafana-server` sur vm-ops ; règle UFW 3000 depuis 10.10.0.13 |
