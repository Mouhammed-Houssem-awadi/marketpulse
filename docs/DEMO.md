# Script de démo (8 min, 9 étapes)

**À faire pendant les heures de bourse (15h30 à 22h, heure de Tunis).** Plan B : vidéo de la démo complète
enregistrée la veille (OBS Studio, gratuit), à lancer sans hésiter si Finnhub ou une VM pose problème.

## Préparation (la veille et 30 min avant)

- [ ] VMs démarrées dans l'ordre ops → compute → web → collect ; `ssh vm-X sudo /opt/marketpulse/scripts/healthcheck.sh` OK partout
- [ ] Racine `marketpulse-ca.crt` importée dans le navigateur ; `marketpulse.local` dans le fichier hosts
- [ ] Une sauvegarde de la nuit existe : `ssh vm-compute ls /var/backups/marketpulse`
- [ ] Une machine « attaquante » sur le LAN (autre VM, ou `10.10.0.1` **pas** utilisée pour l'admin pendant 10 min)
- [ ] Onglets ouverts : dashboard, Grafana ; terminaux : `journalctl -fu mp-collector-finnhub` (vm-collect), vm-ops, vm-compute
- [ ] `mail.env` rempli et rapport testé : `sudo /opt/marketpulse/scripts/daily-report.sh` (email reçu)
- [ ] Le badge « Finnhub : connecté » est vert et les courbes bougent

## Déroulé

| # | Temps | Action | Ce qu'on montre / dit | Notion |
|---|---|---|---|---|
| 1 | 0:00 | Ouvrir `https://marketpulse.local` (le 80 redirige), cliquer sur le cadenas, se connecter (admin) | Certificat, 301, login ; les 9 courbes bougent ; compteur « Pertes UDP » | HTTPS, UDP multicast |
| 2 | 1:00 | Panneau « Corrélations » et « Tech vs IA » | NVDA↔AMD forte, NVDA↔INTC plus faible ; perf moyenne par secteur. « Ces valeurs viennent d'appels RMI vers vm-compute. » | RMI |
| 3 | 2:00 | Créer l'alerte « NVDA dépasse X » avec X juste au-dessus du prix (le champ se pré-remplit à +0,1 %) | La notification arrive dans « Alertes déclenchées » quand le prix franchit le seuil | JMS topic |
| 4 | 3:00 | Placer un ordre simulé « Achat 10 AMD » | PENDING → EXECUTED au dernier prix (queue FIFO, worker). « Aucun vrai trading. » | JMS queue |
| 5 | 3:45 | Sur vm-collect : `sudo systemctl kill --signal=SIGKILL mp-collector-finnhub` (ou `sudo kill -9 $(pgrep -f collector.jar)`), garder `journalctl -fu mp-collector-finnhub` visible | Badge « HORS LIGNE » après ~6 s, puis systemd relance (3 s) et les prix reprennent ; montrer « Scheduled restart job » | heartbeat, systemd |
| 6 | 5:00 | Grafana (`/grafana/`, dashboard « MarketPulse : les 4 VMs ») | Les 4 VMs en ligne, pic CPU de vm-collect au redémarrage de la JVM, réseau multicast | supervision |
| 7 | 5:45 | Depuis la machine attaquante : `for i in $(seq 6); do ssh -p 2222 -o BatchMode=yes pirate@10.10.0.13; done` (ou `hydra -l root -P mots.txt -s 2222 ssh://10.10.0.13`) puis sur vm-web `sudo fail2ban-client status sshd` | IP bannie (visible aussi dans `sudo ufw status`) ; débannir : `sudo fail2ban-client set sshd unbanip <ip>` | Fail2ban, SSH durci |
| 8 | 6:30 | vm-ops : `sudo tail -n 5 /var/log/remote/vm-collect.log` (le kill de l'étape 5 y apparaît) ; vm-compute : `sudo /opt/marketpulse/scripts/restore.sh` → choisir la date de la nuit → `OUI` | Logs des 4 VMs au même endroit ; restauration guidée, nombre de ticks restaurés | Rsyslog, sauvegardes |
| 9 | 7:30 | Ouvrir l'email « [MarketPulse] Rapport quotidien » | Rapport 18:00 : services, marché du jour, alertes, ordres, sauvegarde | cron, mail |

Remarques :
- hydra peut s'arrêter tout de suite avec « does not support password authentication » (les mots de passe sont
  désactivés) : c'est une preuve du durcissement. La boucle `ssh pirate@…` déclenche quand même le bannissement (« Invalid user »).
- Pour l'étape 3 hors séance animée, choisir un seuil très proche du prix ; ou utiliser « passe sous » avec un seuil au-dessus du prix (déclenchement immédiat).
- Ne pas bannir l'IP du poste d'admin : en cas d'erreur, `sudo virsh console vm-<rôle>` (mot de passe de secours `MP_CONSOLE_PASSWORD`) puis `sudo fail2ban-client unban --all`.
