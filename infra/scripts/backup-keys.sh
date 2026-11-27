#!/usr/bin/env bash
# Tâche 13 : depuis le POSTE D'ADMIN, autorise la clé de sauvegarde de vm-compute sur vm-ops.
# La clé est limitée par rrsync au dossier MP_BACKUP_DIR/vm-compute (lecture/écriture rsync uniquement,
# pas de shell, pas de redirection) : une VM compromise ne peut rien faire d'autre sur vm-ops.
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

PUB="$(mp_ssh compute "sudo cat /root/.ssh/mp_backup_ed25519.pub")" || die "clé absente : lancer provision.sh compute"
LINE="command=\"/usr/bin/rrsync $MP_BACKUP_DIR/$MP_COMPUTE_NAME\",restrict $PUB"
mp_ssh ops "sudo install -d -m 700 -o $MP_BACKUP_SSH_USER -g $MP_BACKUP_SSH_USER ~$MP_BACKUP_SSH_USER/.ssh $MP_BACKUP_DIR/$MP_COMPUTE_NAME
    echo '$LINE' | sudo tee ~$MP_BACKUP_SSH_USER/.ssh/authorized_keys >/dev/null
    sudo chown $MP_BACKUP_SSH_USER: ~$MP_BACKUP_SSH_USER/.ssh/authorized_keys
    sudo chmod 600 ~$MP_BACKUP_SSH_USER/.ssh/authorized_keys"
ok "clé de sauvegarde autorisée sur $MP_OPS_NAME (restreinte à $MP_BACKUP_DIR/$MP_COMPUTE_NAME)"
mp_ssh compute "sudo /opt/marketpulse/scripts/backup.sh" && ok "première sauvegarde envoyée"
