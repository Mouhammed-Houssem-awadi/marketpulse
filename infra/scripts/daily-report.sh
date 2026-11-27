#!/usr/bin/env bash
# =============================================================================
# daily-report.sh : rapport quotidien par email (cron 18:00 du lundi au vendredi, vm-compute, root).
# Contenu : état des services et des VMs, activité du marché du jour (base PostgreSQL), alertes et
# ordres simulés, dernière sauvegarde, problèmes signalés par healthcheck sur 24 h.
# Envoi : mailutils -> msmtp -> relais SMTP Gmail (mot de passe d'application, /etc/msmtprc 600).
# Option : --dry-run (affiche le rapport sans l'envoyer)
# =============================================================================
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

DRY=0
[[ "${1:-}" == "--dry-run" ]] && DRY=1
TODAY="$(date +%F)"
REPORT="$(mktemp)"; trap 'rm -f "$REPORT"' EXIT

psql_q() { sudo -u postgres psql -d "$MP_DB_NAME" -X -q -P pager=off "$@" 2>/dev/null; }
reach() { timeout 2 bash -c "</dev/tcp/$1/$2" 2>/dev/null && echo "joignable" || echo "INJOIGNABLE"; }

{
    echo "MarketPulse : rapport quotidien du $TODAY ($(hostname))"
    echo "================================================================"
    echo
    echo "## VMs"
    printf '  %-11s %-15s %s\n' "$MP_COLLECT_NAME" "$MP_COLLECT_HOST" "SSH $(reach "$MP_COLLECT_HOST" "$MP_SSH_PORT")"
    printf '  %-11s %-15s %s\n' "$MP_COMPUTE_NAME" "$MP_COMPUTE_HOST" "local"
    printf '  %-11s %-15s %s\n' "$MP_WEB_NAME" "$MP_WEB_HOST" "HTTPS $(reach "$MP_WEB_HOST" 443)"
    printf '  %-11s %-15s %s\n' "$MP_OPS_NAME" "$MP_OPS_HOST" "SSH $(reach "$MP_OPS_HOST" "$MP_SSH_PORT")"
    echo
    echo "## Services de vm-compute"
    for s in mp-compute postgresql activemq prometheus-node-exporter rsyslog fail2ban; do
        printf '  %-26s %s\n' "$s" "$(systemctl is-active "$s" 2>/dev/null || true)"
    done
    echo "  charge : $(cut -d' ' -f1-3 /proc/loadavg) | RAM : $(free -m | awk '/Mem:/ {printf "%d/%d Mo", $3, $2}') | disque / : $(df -P / | awk 'NR==2 {print $5}')"
    echo
    echo "## Marché du jour (ticks reçus en multicast et enregistrés)"
    psql_q -c "SELECT symbol AS symbole, count(*) AS ticks,
                      round((array_agg(price ORDER BY ts))[1], 2) AS ouverture,
                      round((array_agg(price ORDER BY ts DESC))[1], 2) AS dernier,
                      round(100 * ((array_agg(price ORDER BY ts DESC))[1] / (array_agg(price ORDER BY ts))[1] - 1), 2) AS \"var_%\"
               FROM ticks WHERE ts::date = current_date GROUP BY symbol ORDER BY 5 DESC;" \
        || echo "  (base indisponible)"
    echo "## Alertes déclenchées aujourd'hui"
    psql_q -c "SELECT id, symbol, condition, threshold, trigger_price, to_char(triggered_at, 'HH24:MI:SS') AS heure
               FROM alerts WHERE triggered_at::date = current_date ORDER BY id;" || true
    echo "## Ordres simulés aujourd'hui"
    psql_q -c "SELECT status, count(*) AS nombre, sum(quantity) AS quantite FROM orders
               WHERE created_at::date = current_date GROUP BY status;" || true
    echo "## Dernière sauvegarde"
    LAST="$(find /var/backups/marketpulse -mindepth 1 -maxdepth 1 -type d -printf '%f\n' 2>/dev/null | sort | tail -1)"
    if [[ -n "$LAST" ]]; then
        echo "  $LAST ($(du -sh "/var/backups/marketpulse/$LAST" | cut -f1)) ; $(grep -c . /var/backups/marketpulse/"$LAST"/SHA256SUMS) fichiers"
    else
        echo "  AUCUNE sauvegarde trouvée"
    fi
    tail -n 2 /var/log/mp-backup.log 2>/dev/null | sed 's/^/  /' || true
    echo
    echo "## Problèmes signalés par healthcheck (24 h)"
    journalctl -t mp-healthcheck -p err --since "-24h" --no-pager -o short 2>/dev/null | tail -n 20 | sed 's/^/  /' || true
    echo "  (fin)"
} > "$REPORT"

if [[ $DRY -eq 1 ]]; then
    cat "$REPORT"
    exit 0
fi
[[ -r /etc/marketpulse/mail.env ]] || die "/etc/marketpulse/mail.env absent : rapport non envoyé"
TO="$(grep -E '^REPORT_TO=' /etc/marketpulse/mail.env | cut -d= -f2-)"
mail -s "[MarketPulse] Rapport quotidien $TODAY" "$TO" < "$REPORT"
ok "rapport envoyé à $TO"
logger -t mp-report "rapport quotidien envoyé à $TO" 2>/dev/null || true
