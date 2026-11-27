#!/usr/bin/env bash
# Test de panne SR (tâche 7) : arrêt de vm-compute (service mp-compute) ; le flux multicast et le
# dashboard doivent continuer, seuls calculs / alertes / ordres deviennent indisponibles.
# À lancer depuis le poste d'admin. Demande le mot de passe admin du dashboard.
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

URL="https://${MP_DOMAIN}"
JAR="$(mktemp)"; trap 'rm -f "$JAR"' EXIT
read -r -s -p "Mot de passe admin du dashboard : " PASS; echo
curl -sk -c "$JAR" -o /dev/null -w '%{http_code}' --resolve "${MP_DOMAIN}:443:${MP_WEB_HOST}" \
     -d "username=admin" --data-urlencode "password=$PASS" "$URL/login" | grep -q 302 || die "login refusé"

status() { curl -sk -b "$JAR" --resolve "${MP_DOMAIN}:443:${MP_WEB_HOST}" "$URL/api/status"; }
received() { status | python3 -c 'import sys,json;print(json.load(sys.stdin)["flow"]["received"])'; }

R1="$(received)"; log "ticks reçus par vm-web : $R1"
log "arrêt de mp-compute"
mp_ssh compute "sudo systemctl stop mp-compute"
sleep 10
R2="$(received)"; log "ticks reçus par vm-web 10 s plus tard : $R2"
CODE="$(curl -sk -b "$JAR" -o /dev/null -w '%{http_code}' --resolve "${MP_DOMAIN}:443:${MP_WEB_HOST}" "$URL/api/analytics/sectors")"
log "API calculs : HTTP $CODE (503 attendu)"
status | python3 -m json.tool | grep -A3 '"compute"'
log "redémarrage de mp-compute"
mp_ssh compute "sudo systemctl start mp-compute"
if [[ "$R2" -gt "$R1" && "$CODE" == "503" ]]; then ok "le flux continue sans vm-compute (attendu hors heures de bourse : 0 tick, refaire en séance)"; else warn "résultat inattendu"; fi
