#!/usr/bin/env bash
# =============================================================================
# restore.sh : restauration INTERACTIVE de la base marketpulse (vm-compute, root).
#   - liste les sauvegardes locales ; si absentes localement, les rapatrie depuis vm-ops ;
#   - choix d'une date, vérification SHA-256, confirmation ;
#   - arrêt de mp-compute, pg_restore --clean, redémarrage ;
#   - les configs sont extraites dans /root/restore-<date>/ pour comparaison (non écrasées).
# Non interactif (tests) : restore.sh --date AAAA-MM-JJ --yes [--local-only]
# =============================================================================
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
require_root
load_network_conf

LOCAL_ROOT="${MP_LOCAL_BACKUP_DIR:-/var/backups/marketpulse}"
KEY="${MP_BACKUP_KEY:-/root/.ssh/mp_backup_ed25519}"
DATE="" YES=0 LOCAL_ONLY=0
while [[ $# -gt 0 ]]; do
    case "$1" in
        --date) DATE="$2"; shift 2 ;;
        --yes) YES=1; shift ;;
        --local-only) LOCAL_ONLY=1; shift ;;
        *) die "option inconnue : $1" ;;
    esac
done

if [[ $LOCAL_ONLY -eq 0 && -r "$KEY" ]]; then
    log "synchronisation des sauvegardes depuis $MP_OPS_NAME"
    install -d -m 700 "$LOCAL_ROOT"
    rsync -a -e "ssh -p $MP_SSH_PORT -i $KEY -o BatchMode=yes" \
        "${MP_BACKUP_SSH_USER}@${MP_OPS_HOST}:./" "$LOCAL_ROOT/" || warn "vm-ops injoignable : sauvegardes locales seulement"
fi

mapfile -t DATES < <(find "$LOCAL_ROOT" -mindepth 1 -maxdepth 1 -type d -printf '%f\n' 2>/dev/null | sort -r)
[[ ${#DATES[@]} -gt 0 ]] || die "aucune sauvegarde dans $LOCAL_ROOT"

if [[ -z "$DATE" ]]; then
    echo "Sauvegardes disponibles :"
    PS3="Numéro de la sauvegarde à restaurer : "
    select d in "${DATES[@]}"; do
        [[ -n "${d:-}" ]] && { DATE="$d"; break; }
        echo "choix invalide"
    done
fi
DIR="$LOCAL_ROOT/$DATE"
[[ -d "$DIR" ]] || die "sauvegarde $DATE introuvable"
DUMP="$DIR/db-$MP_DB_NAME.dump"
[[ -f "$DUMP" ]] || die "pas de dump de base dans $DIR"

log "vérification des empreintes"
(cd "$DIR" && sha256sum -c --quiet SHA256SUMS) || die "sauvegarde corrompue (SHA256SUMS)"
cat "$DIR/INFO" 2>/dev/null || true

if [[ $YES -eq 0 ]]; then
    read -r -p "La base $MP_DB_NAME va être REMPLACÉE par la sauvegarde du $DATE. Taper OUI pour continuer : " answer
    [[ "$answer" == "OUI" ]] || die "abandon"
fi

WAS_ACTIVE=0
if systemctl is-active --quiet mp-compute 2>/dev/null; then
    WAS_ACTIVE=1
    log "arrêt de mp-compute"
    systemctl stop mp-compute
fi
log "pg_restore de $DUMP"
# voulu : root écrit/lit le fichier, postgres ne voit que le flux (le dossier est en 700 root)
# shellcheck disable=SC2024
sudo -u postgres pg_restore --clean --if-exists --no-owner --role="$MP_DB_USER" -d "$MP_DB_NAME" < "$DUMP"
sudo -u postgres psql -d "$MP_DB_NAME" -tAc \
    "SELECT 'ticks=' || (SELECT count(*) FROM ticks) || ' alertes=' || (SELECT count(*) FROM alerts) || ' ordres=' || (SELECT count(*) FROM orders)"
if [[ $WAS_ACTIVE -eq 1 ]]; then
    systemctl start mp-compute
    ok "mp-compute redémarré"
fi

OUT="/root/restore-$DATE"
install -d -m 700 "$OUT"
tar -xzf "$DIR/configs.tar.gz" -C "$OUT"
ok "base restaurée depuis $DATE ; configs extraites dans $OUT (à comparer, rien n'a été écrasé)"
logger -t mp-backup -p user.notice "restauration de la sauvegarde $DATE" 2>/dev/null || true
