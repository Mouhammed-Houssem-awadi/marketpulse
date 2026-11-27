#!/usr/bin/env bash
# Tâche 9 : depuis le POSTE D'ADMIN, crée une clé ed25519 (si absente) et l'installe sur les 4 VMs.
# Inutile avec infra/kvm/create-vms.sh (la clé est injectée par cloud-init) ; utile si une VM a été
# installée à la main (ISO) : à lancer AVANT le durcissement SSH (port 22 avec mot de passe).
# Usage : ./ssh-keys.sh [port]   (port 22 par défaut ; 2222 si le durcissement est déjà en place)
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

PORT="${1:-22}"
KEY="$HOME/.ssh/marketpulse_ed25519"
if [[ ! -f "$KEY" ]]; then
    log "création de la clé $KEY"
    ssh-keygen -t ed25519 -a 100 -f "$KEY" -C "marketpulse-admin@$(hostname)"
fi
for vm in collect compute web ops; do
    ip="$(vm_ip "$vm")"
    log "copie de la clé vers ${MP_ADMIN_SSH_USER}@$ip:$PORT"
    ssh-copy-id -i "$KEY.pub" -p "$PORT" "${MP_ADMIN_SSH_USER}@$ip"
done

write_ssh_config "$KEY"
ok "clés installées. Vérifier : ssh -i $KEY -p $PORT ${MP_ADMIN_SSH_USER}@${MP_WEB_HOST} hostname"
