# Pare-feu UFW : résultat attendu de `sudo ufw status numbered`

Appliquer sur chaque VM : `sudo /opt/marketpulse/infra/ufw/rules-<vm>.sh` (appelé par provision.sh).
Test sans rien modifier : `DRY_RUN=1 ./rules-<vm>.sh`. Politique par défaut : `deny (incoming), allow (outgoing)`.

| VM | Règles (To / Action / From) |
|---|---|
| vm-collect | 2222/tcp ALLOW 10.10.0.0/24 ; 9100/tcp ALLOW 10.10.0.14 |
| vm-compute | 2222/tcp ALLOW 10.10.0.0/24 ; 9100/tcp ALLOW 10.10.0.14 ; 1099/tcp ALLOW 10.10.0.13 ; 1100/tcp ALLOW 10.10.0.13 ; 61616/tcp ALLOW 10.10.0.13 ; 239.1.1.1 5000/udp ALLOW 10.10.0.11 |
| vm-web | 2222/tcp ALLOW 10.10.0.0/24 ; 9100/tcp ALLOW 10.10.0.14 ; 443/tcp ALLOW Anywhere ; 80/tcp ALLOW Anywhere ; 239.1.1.1 5000/udp ALLOW 10.10.0.11 ; 239.1.1.2 5001/udp ALLOW 10.10.0.11 |
| vm-ops | 2222/tcp ALLOW 10.10.0.0/24 ; 514/tcp ALLOW 10.10.0.0/24 ; 514/udp ALLOW 10.10.0.0/24 ; 3000/tcp ALLOW 10.10.0.13 |

Remarques :
- Le multicast entrant doit être autorisé explicitement (groupe + port + émetteur vm-collect), sinon UFW le bloque.
- PostgreSQL (5432), Javalin (7070) et Prometheus (9090) n'écoutent que localement et ne sont pas ouverts.
- Le port 22 n'est jamais ouvert, sauf pendant la transition avant le durcissement SSH (avertissement affiché).
