# Plan des 10 slides (5 min, environ 30 s par slide)

| # | Titre | Contenu (une idée par slide) | Visuel | Orateur |
|---|---|---|---|---|
| 1 | MarketPulse | Suivi temps réel de 9 actions Tech et IA, 4 VMs, 0 DT | logo + 9 symboles | A + B |
| 2 | Le problème | Diffuser des prix à plusieurs consommateurs, calculer à distance, alerter, administrer en sécurité | 3 pictos : flux, calcul, admin | A |
| 3 | Architecture | 4 VMs, flux et ports ; Finnhub → multicast → RMI/JMS → HTTPS | `docs/ARCHITECTURE.md` (schéma) | A |
| 4 | Choix techniques | UDP multicast vs TCP, RMI, ActiveMQ topic/queue, Javalin + Chart.js, PostgreSQL ; tout gratuit | tableau choix / pourquoi | A |
| 5 | Trame et pertes | `TICK\|NVDA\|142.37\|1200\|ts\|48211\|FINNHUB`, 44 octets, numéro de séquence → pertes mesurées | trame annotée + compteur « Pertes UDP » | A |
| 6 | Pannes | heartbeat 2 s, hors ligne à 6 s, systemd relance en 3 s ; vm-compute en panne : le flux continue | chronogramme kill -9 → détection → relance | A |
| 7 | Infra Linux | provision.sh (VM de zéro), systemd, network.conf unique, deploy.sh | arbre `infra/` | B |
| 8 | Sécurité | SSH 2222 clés seules, UFW moindre privilège (RMI depuis vm-web), HTTPS, Fail2ban, secrets hors Git | tableau des ports UFW | B |
| 9 | Exploitation | Rsyslog central, Prometheus + Grafana, sauvegardes 02:00 + restore, healthcheck, rapport 18:00 | capture Grafana | B |
| 10 | Bilan | Réalisé, tests (72 automatiques, charge, pannes), points faibles assumés, améliorations | 3 colonnes | A + B |

Conseils : pas plus de 3 lignes de texte par slide, les chiffres mesurés (détection 5,7-6 s, 0 perte à 10 000 ticks/s en local),
et annoncer à chaque slide l'étape de démo qui le prouvera.
