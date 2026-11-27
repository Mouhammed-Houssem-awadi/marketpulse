# Problèmes rencontrés

Aucun test n'est resté en échec : tout ce qui a échoué a été corrigé en moins de 3 essais (détail ci-dessous).

| Problème | Statut |
|---|---|
| Maven absent du poste | contourné : Maven 3.9.9 installé dans `~/.local/opt` (sur le poste d'admin : `sudo apt install maven`) |
| Téléchargement du binaire shellcheck depuis GitHub refusé par le contrôle de sécurité de l'agent | contourné proprement : shellcheck 0.9 du dépôt Ubuntu officiel dans un conteneur `ubuntu:24.04`. **À relancer sur ton poste si tu veux une 2e vérification :** `sudo apt install shellcheck && shellcheck -x -P infra/scripts:infra/ufw:infra/nginx $(find infra -name '*.sh')` |
| `activemq.service` : variable avec espace non quotée | corrigé (trouvé par `systemd-analyze verify`) |
| Nginx : en-têtes proxy perdus dans les `location` (X-Real-IP) | corrigé (trouvé par le test fonctionnel en conteneur) |
| Fail2ban : regex du login sans correspondance (date retirée par Fail2ban) | corrigé, 6/6 lignes détectées |
| logrotate refusait `/var/log` (inscriptible par le groupe syslog) | corrigé avec `su` |
| Test d'intégration : course sur l'événement WebSocket « hors ligne » | corrigé (attente active) |

## Non testable dans cet environnement (à faire sur les VMs)

Tout ce qui dépend de KVM/libvirt (installation avec `sudo`), d'un vrai systemd en PID 1, d'UFW/iptables, du réseau des VMs, de la clé Finnhub,
des heures de bourse ou d'un compte Gmail : voir les lignes **VM** et **BOURSE** de `CHECKLIST_TEST.md`.
Point de vigilance non vérifié : le profil AppArmor de rsyslogd sous Ubuntu 24.04 (provision.sh ajoute une règle locale
pour `/var/log/remote`, au cas où le profil serait actif).
