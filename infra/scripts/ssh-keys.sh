#!/usr/bin/env bash
# Tâche 9 : depuis le POSTE D'ADMIN, crée une clé ed25519 (si absente) et l'installe sur les 4 VMs.
# À lancer AVANT le durcissement SSH (les VMs écoutent encore sur le port 22 avec mot de passe).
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

CFG="$HOME/.ssh/config"
if ! grep -q "# marketpulse" "$CFG" 2>/dev/null; then
    log "ajout des alias dans $CFG (ssh vm-web, etc.)"
    {
        echo "# marketpulse"
        for vm in collect compute web ops; do
            # alias ET adresse IP : deploy.sh et les scripts de test se connectent par IP
            printf 'Host vm-%s %s\n    HostName %s\n    Port %s\n    User %s\n    IdentityFile %s\n    IdentitiesOnly yes\n' \
                "$vm" "$(vm_ip "$vm")" "$(vm_ip "$vm")" "$MP_SSH_PORT" "$MP_ADMIN_SSH_USER" "$KEY"
        done
    } >> "$CFG"
    chmod 600 "$CFG"
fi
ok "clés installées. Vérifier : ssh -i $KEY -p $PORT ${MP_ADMIN_SSH_USER}@${MP_WEB_HOST} hostname"
