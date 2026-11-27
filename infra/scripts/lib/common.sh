#!/usr/bin/env bash
# Fonctions communes aux scripts MarketPulse. À sourcer : . "$(dirname "$0")/lib/common.sh"
# Charge le plan d'adressage (infra/env/network.conf dans le dépôt, /etc/marketpulse/network.conf sur les VMs).

MP_LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MP_INFRA_DIR="$(cd "$MP_LIB_DIR/../.." && pwd)"

log()  { printf '[%s] %s\n' "$(date '+%F %T')" "$*"; }
ok()   { printf '[%s] OK  %s\n' "$(date '+%F %T')" "$*"; }
warn() { printf '[%s] ATTENTION %s\n' "$(date '+%F %T')" "$*" >&2; }
die()  { printf '[%s] ERREUR %s\n' "$(date '+%F %T')" "$*" >&2; exit 1; }

load_network_conf() {
    local f
    for f in "${MP_NETWORK_CONF:-}" "$MP_INFRA_DIR/env/network.conf" /etc/marketpulse/network.conf; do
        if [[ -n "$f" && -r "$f" ]]; then
            set -a
            # shellcheck source=/dev/null
            . "$f"
            set +a
            export MP_NETWORK_CONF_LOADED="$f"
            return 0
        fi
    done
    die "network.conf introuvable (infra/env/network.conf ou /etc/marketpulse/network.conf)"
}

require_root() {
    [[ $EUID -eq 0 ]] || die "ce script doit être lancé avec sudo"
}

# Nom de VM -> IP, à partir de network.conf
vm_ip() {
    case "$1" in
        collect|vm-collect) echo "$MP_COLLECT_HOST" ;;
        compute|vm-compute) echo "$MP_COMPUTE_HOST" ;;
        web|vm-web)         echo "$MP_WEB_HOST" ;;
        ops|vm-ops)         echo "$MP_OPS_HOST" ;;
        *) die "VM inconnue : $1 (collect, compute, web, ops)" ;;
    esac
}

# ssh/scp vers une VM avec le port durci et l'utilisateur d'admin
mp_ssh() {
    local vm="$1"; shift
    ssh -p "$MP_SSH_PORT" -o ConnectTimeout=5 "${MP_ADMIN_SSH_USER}@$(vm_ip "$vm")" "$@"
}

mp_scp() {
    # usage : mp_scp <vm> <fichier local...> <destination distante>
    local vm="$1"; shift
    local dest="${*: -1}"
    local files=("${@:1:$#-1}")
    scp -P "$MP_SSH_PORT" -o ConnectTimeout=5 "${files[@]}" "${MP_ADMIN_SSH_USER}@$(vm_ip "$vm"):$dest"
}

# Ajoute (une seule fois) dans ~/.ssh/config des alias vm-<rôle> ET les IPs, avec le port durci et la clé.
write_ssh_config() {
    local key="$1" cfg="$HOME/.ssh/config" vm
    grep -q "# marketpulse" "$cfg" 2>/dev/null && return 0
    mkdir -p "$HOME/.ssh"
    {
        echo "# marketpulse"
        for vm in collect compute web ops; do
            printf 'Host vm-%s %s\n    HostName %s\n    Port %s\n    User %s\n    IdentityFile %s\n    IdentitiesOnly yes\n' \
                "$vm" "$(vm_ip "$vm")" "$(vm_ip "$vm")" "$MP_SSH_PORT" "$MP_ADMIN_SSH_USER" "$key"
        done
    } >> "$cfg"
    chmod 600 "$cfg"
}

# Génère un fichier de config depuis un modèle en ne remplaçant QUE les variables MP_* (les $host de nginx restent).
render() {
    local src="$1" dst="$2"
    command -v envsubst >/dev/null || die "envsubst absent (paquet gettext-base)"
    local vars
    vars="$(compgen -v | grep '^MP_' | sed 's/^/$/' | tr '\n' ' ')"
    envsubst "$vars" < "$src" > "$dst"
}
