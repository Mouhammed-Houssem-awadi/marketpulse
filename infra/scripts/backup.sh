#!/usr/bin/env bash
# =============================================================================
# backup.sh : sauvegarde quotidienne (cron 02:00 sur vm-compute, en root).
#   1. pg_dump de la base marketpulse (format custom, restaurable par pg_restore) ;
#   2. tar de /etc et des configs MarketPulse / ActiveMQ ;
#   3. sommes SHA-256 ;
#   4. rotation locale sur MP_BACKUP_RETENTION_DAYS jours (7) ;
#   5. rsync sur SSH (port durci) vers vm-ops : miroir du dossier local (--delete => même rotation).
# Options : --local-only (pas de rsync, pour les tests)
# =============================================================================
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
require_root
load_network_conf

umask 077
LOCAL_ROOT="${MP_LOCAL_BACKUP_DIR:-/var/backups/marketpulse}"
KEY="${MP_BACKUP_KEY:-/root/.ssh/mp_backup_ed25519}"
DATE="$(date +%F)"
DEST="$LOCAL_ROOT/$DATE"
LOCAL_ONLY=0
[[ "${1:-}" == "--local-only" ]] && LOCAL_ONLY=1

notify() { logger -t mp-backup -p "user.$1" "$2" 2>/dev/null || true; }
trap 'notify err "ÉCHEC de la sauvegarde $DATE (ligne $LINENO)"; warn "sauvegarde échouée"' ERR

log "== sauvegarde $DATE de $(hostname) vers $DEST"
install -d -m 700 "$LOCAL_ROOT"
rm -rf "$DEST"
install -d -m 700 "$DEST"

# 1. base de données
if command -v pg_dump >/dev/null && sudo -u postgres psql -tAc "SELECT 1 FROM pg_database WHERE datname='$MP_DB_NAME'" 2>/dev/null | grep -q 1; then
    # voulu : root écrit/lit le fichier, postgres ne voit que le flux (le dossier est en 700 root)
    # shellcheck disable=SC2024
    sudo -u postgres pg_dump -Fc "$MP_DB_NAME" > "$DEST/db-$MP_DB_NAME.dump"
    ok "pg_dump : $(du -h "$DEST/db-$MP_DB_NAME.dump" | cut -f1)"
else
    warn "pas de base $MP_DB_NAME sur cette machine : pg_dump sauté"
fi

# 2. configurations (les .env secrets en font partie : le dépôt de sauvegarde est en 700)
CONFIGS=(/etc)
for d in /opt/marketpulse/infra /opt/activemq/conf; do
    [[ -e "$d" ]] && CONFIGS+=("$d")
done
tar --warning=no-file-changed -czf "$DEST/configs.tar.gz" "${CONFIGS[@]}" 2>/dev/null || [[ $? -eq 1 ]]
ok "tar : ${CONFIGS[*]} ($(du -h "$DEST/configs.tar.gz" | cut -f1))"

# 3. empreintes
(cd "$DEST" && sha256sum -- * > SHA256SUMS)
echo "$(hostname) $(date -Is)" > "$DEST/INFO"

# 4. rotation locale
find "$LOCAL_ROOT" -mindepth 1 -maxdepth 1 -type d -mtime +"$((MP_BACKUP_RETENTION_DAYS - 1))" -print -exec rm -rf {} +
ok "rotation : $(find "$LOCAL_ROOT" -mindepth 1 -maxdepth 1 -type d | wc -l) sauvegarde(s) conservée(s)"

# 5. copie distante
if [[ $LOCAL_ONLY -eq 0 ]]; then
    [[ -r "$KEY" ]] || die "clé $KEY absente (provision.sh compute + scripts/backup-keys.sh)"
    rsync -a --delete -e "ssh -p $MP_SSH_PORT -i $KEY -o BatchMode=yes -o StrictHostKeyChecking=accept-new" \
        "$LOCAL_ROOT/" "${MP_BACKUP_SSH_USER}@${MP_OPS_HOST}:./"
    ok "rsync vers ${MP_OPS_NAME}:$MP_BACKUP_DIR/$(hostname)/"
fi
notify info "sauvegarde $DATE OK"
ok "sauvegarde terminée"
