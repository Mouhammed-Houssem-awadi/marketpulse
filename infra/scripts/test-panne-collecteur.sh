#!/usr/bin/env bash
# Test de panne SR (tâche 7) : kill -9 du collecteur Finnhub, mesure du délai de détection
# par vm-web (heartbeats manquants) et du redémarrage par systemd.
# À lancer depuis le poste d'admin (clés SSH installées). Usage : ./test-panne-collecteur.sh
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

log "1/4 état initial"
mp_ssh collect "systemctl is-active mp-collector-finnhub" || die "le collecteur ne tourne pas"
mp_ssh web "systemctl is-active mp-web" || die "mp-web ne tourne pas"

T0="$(mp_ssh collect "date '+%Y-%m-%d %H:%M:%S'")"
log "2/4 kill -9 du collecteur à $T0 (heure de vm-collect)"
mp_ssh collect "sudo systemctl kill --signal=SIGKILL mp-collector-finnhub"

log "3/4 attente de la détection sur vm-web (max 15 s)"
DETECT=""
for _ in $(seq 1 30); do
    DETECT="$(mp_ssh web "journalctl -u mp-web --since '$T0' --no-pager -o cat | grep -m1 'HORS LIGNE' || true")"
    [[ -n "$DETECT" ]] && break
    sleep 0.5
done
[[ -n "$DETECT" ]] || die "aucune détection HORS LIGNE dans les logs de mp-web"
ok "détection : $DETECT"
echo "    (le nombre de ms indiqué = silence depuis le dernier heartbeat, doit être ~6000)"

log "4/4 redémarrage par systemd (Restart=on-failure, RestartSec=3)"
sleep 5
mp_ssh collect "systemctl is-active mp-collector-finnhub" && ok "collecteur relancé par systemd"
mp_ssh collect "journalctl -u mp-collector-finnhub --since '$T0' --no-pager | grep -E 'Main process exited|Scheduled restart|Started' || true"
for _ in $(seq 1 20); do
    BACK="$(mp_ssh web "journalctl -u mp-web --since '$T0' --no-pager -o cat | grep -m1 'EN LIGNE' || true")"
    [[ -n "$BACK" ]] && { ok "vm-web : $BACK"; exit 0; }
    sleep 0.5
done
die "le collecteur n'est pas revenu EN LIGNE sur vm-web"
