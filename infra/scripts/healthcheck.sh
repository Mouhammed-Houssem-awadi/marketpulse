#!/usr/bin/env bash
# =============================================================================
# healthcheck.sh : contrôle de santé (cron toutes les 5 min, sur chaque VM, en root).
#   - services attendus selon le rôle de la VM (déduit du nom d'hôte vm-<rôle>) ;
#   - disques > 90 % ;
#   - vérifications réseau propres au rôle (ports en écoute, HTTPS local).
# Problème => message « mp-healthcheck » en priorité err dans syslog (centralisé sur vm-ops) et,
# sur vm-compute, email au premier passage en échec (pas un email toutes les 5 min).
# Code de sortie : 0 = OK, 1 = au moins un problème.
# =============================================================================
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

ROLE="${1:-$(hostname | sed -n 's/^vm-//p')}"
DISK_MAX="${MP_DISK_MAX_PCT:-90}"
STATE_DIR=/var/lib/marketpulse
STATE="$STATE_DIR/health.status"
PROBLEMS=()

case "$ROLE" in
    collect) SERVICES=(mp-collector-finnhub) ;;
    compute) SERVICES=(mp-compute postgresql activemq) ;;
    web)     SERVICES=(mp-web nginx) ;;
    ops)     SERVICES=(prometheus grafana-server) ;;
    *) die "rôle inconnu '$ROLE' (nom d'hôte vm-<rôle> ou argument collect|compute|web|ops)" ;;
esac
SERVICES+=(prometheus-node-exporter rsyslog fail2ban ssh cron)

# 1. services
for s in "${SERVICES[@]}"; do
    if systemctl is-active --quiet "$s"; then
        echo "OK      service $s"
    else
        PROBLEMS+=("service $s : $(systemctl is-active "$s" 2>/dev/null || true)")
    fi
done
if ufw status 2>/dev/null | grep -q "Status: active"; then echo "OK      pare-feu UFW actif"; else PROBLEMS+=("UFW inactif"); fi

# 2. disques
while read -r pct mount; do
    p="${pct%\%}"
    if (( p > DISK_MAX )); then PROBLEMS+=("disque $mount plein à $pct (> $DISK_MAX %)"); else echo "OK      disque $mount $pct"; fi
done < <(df -P -x tmpfs -x devtmpfs -x squashfs -x overlay | awk 'NR>1 {print $5, $6}')

# 3. contrôles propres au rôle
port_listening() { ss -Htln "sport = :$1" | grep -q .; }
case "$ROLE" in
    compute)
        for p in "$MP_RMI_REGISTRY_PORT" "$MP_RMI_OBJECT_PORT" "$MP_JMS_PORT" "$MP_DB_PORT"; do
            if port_listening "$p"; then echo "OK      port $p en écoute"; else PROBLEMS+=("port $p fermé"); fi
        done ;;
    web)
        code="$(curl -sk -o /dev/null -w '%{http_code}' --max-time 5 --resolve "$MP_DOMAIN:443:127.0.0.1" "https://$MP_DOMAIN/login" || true)"
        if [[ "$code" == 200 ]]; then echo "OK      HTTPS /login ($code)"; else PROBLEMS+=("HTTPS /login répond $code"); fi ;;
    ops)
        if port_listening "$MP_SYSLOG_PORT"; then echo "OK      rsyslog $MP_SYSLOG_PORT"; else PROBLEMS+=("rsyslog n'écoute pas sur $MP_SYSLOG_PORT"); fi ;;
esac

# 4. bilan
install -d -m 755 "$STATE_DIR"
PREVIOUS="$(cut -d' ' -f1 "$STATE" 2>/dev/null || echo OK)"
if [[ ${#PROBLEMS[@]} -eq 0 ]]; then
    echo "OK $(date -Is)" > "$STATE"
    log "santé de $(hostname) : OK"
    exit 0
fi
MSG="$(hostname) : ${#PROBLEMS[@]} problème(s) : $(printf '%s ; ' "${PROBLEMS[@]}")"
echo "KO $(date -Is) $MSG" > "$STATE"
logger -t mp-healthcheck -p user.err "$MSG" 2>/dev/null || true
warn "$MSG"
if [[ "$PREVIOUS" == OK && -x /usr/bin/mail && -r /etc/marketpulse/mail.env ]]; then
    TO="$(grep -E '^REPORT_TO=' /etc/marketpulse/mail.env | cut -d= -f2-)"
    printf '%s\n' "${PROBLEMS[@]}" | mail -s "[MarketPulse] ALERTE santé $(hostname)" "$TO" || warn "email non envoyé"
fi
exit 1
