#!/usr/bin/env bash
# =============================================================================
# provision.sh : installe une VM MarketPulse DE ZÉRO (Ubuntu Server 24.04). Idempotent.
#
# Usage (sur la VM, depuis une copie du dossier infra/) :
#   sudo ./infra/scripts/provision.sh <collect|compute|web|ops> [--no-ssh-hardening]
#
# Prérequis : Ubuntu installé, utilisateur d'admin (network.conf : MP_ADMIN_SSH_USER) avec sa clé SSH
# déjà copiée (scripts/ssh-keys.sh), accès Internet par la carte NAT.
# =============================================================================
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
require_root
load_network_conf

ROLE="${1:-}"
HARDEN_SSH=1
[[ "${2:-}" == "--no-ssh-hardening" ]] && HARDEN_SSH=0
case "$ROLE" in collect|compute|web|ops) ;; *) die "usage : $0 <collect|compute|web|ops> [--no-ssh-hardening]" ;; esac

export MP_VM_IP; MP_VM_IP="$(vm_ip "$ROLE")"
VM_NAME="vm-$ROLE"
INFRA="$MP_INFRA_DIR"
export DEBIAN_FRONTEND=noninteractive

# ----------------------------------------------------------------------------- utilitaires
render_to() {      # render_to <modèle> <destination> <mode>
    local tmp; tmp="$(mktemp)"
    render "$1" "$tmp"
    install -D -m "$3" "$tmp" "$2"
    rm -f "$tmp"
}
apt_install() {
    apt-get install -y --no-install-recommends "$@" >/dev/null
}

# ----------------------------------------------------------------------------- 1. système de base
step_base() {
    log "== 1. paquets de base, nom d'hôte, /etc/hosts"
    apt-get update -qq
    apt_install ca-certificates curl gnupg gettext-base rsync python3 ufw fail2ban rsyslog logrotate \
        prometheus-node-exporter openssh-server cron tzdata
    timedatectl set-timezone Africa/Tunis || true
    hostnamectl set-hostname "$VM_NAME"
    # bloc géré dans /etc/hosts (remplacé à chaque exécution)
    sed -i '/# BEGIN marketpulse/,/# END marketpulse/d' /etc/hosts
    cat >> /etc/hosts <<HOSTS
# BEGIN marketpulse
$MP_COLLECT_HOST $MP_COLLECT_NAME
$MP_COMPUTE_HOST $MP_COMPUTE_NAME
$MP_WEB_HOST $MP_WEB_NAME $MP_DOMAIN
$MP_OPS_HOST $MP_OPS_NAME
# END marketpulse
HOSTS
    ok "base installée ($VM_NAME, $MP_VM_IP)"
}

# ----------------------------------------------------------------------------- 2. réseau host-only
step_network() {
    log "== 2. IP fixe $MP_VM_IP sur $MP_MCAST_IFACE (netplan)"
    ip link show "$MP_MCAST_IFACE" >/dev/null 2>&1 || die "interface $MP_MCAST_IFACE absente (carte host-only ?)"
    render_to "$INFRA/netplan/60-marketpulse-hostonly.yaml" /etc/netplan/60-marketpulse-hostonly.yaml 600
    netplan generate && netplan apply
    ok "réseau : $(ip -4 -o addr show dev "$MP_MCAST_IFACE" | awk '{print $4}')"
}

# ----------------------------------------------------------------------------- 3. utilisateur et dossiers
step_user() {
    log "== 3. utilisateur de service 'marketpulse' (sans shell) et dossiers"
    if ! id marketpulse >/dev/null 2>&1; then
        useradd --system --no-create-home --home-dir /opt/marketpulse --shell /usr/sbin/nologin marketpulse
    fi
    install -d -m 755 -o root -g marketpulse /opt/marketpulse /opt/marketpulse/scripts
    install -d -m 750 -o root -g marketpulse /etc/marketpulse
    install -m 644 "$INFRA/env/network.conf" /etc/marketpulse/network.conf
    # scripts d'exploitation + bibliothèque
    install -d -m 755 /opt/marketpulse/scripts/lib /opt/marketpulse/infra
    install -m 755 "$INFRA"/scripts/*.sh /opt/marketpulse/scripts/
    install -m 644 "$INFRA"/scripts/lib/common.sh /opt/marketpulse/scripts/lib/common.sh
    ok "utilisateur et dossiers prêts"
}

# Crée /etc/marketpulse/<nom>.env depuis l'exemple s'il n'existe pas (600, propriétaire marketpulse)
ensure_env() {
    local name="$1" dst="/etc/marketpulse/$1.env"
    if [[ ! -f "$dst" ]]; then
        install -m 600 -o marketpulse -g marketpulse "$INFRA/env/$name.env.example" "$dst"
        warn "$dst créé avec des valeurs FACTICES : l'éditer (sudo nano $dst) puis relancer provision.sh"
    fi
    chown marketpulse:marketpulse "$dst"
    chmod 600 "$dst"
    if grep -q 'CHANGE_ME' "$dst"; then
        warn "$dst contient encore des valeurs CHANGE_ME"
    fi
}

# ----------------------------------------------------------------------------- 4. SSH durci
step_ssh() {
    [[ $HARDEN_SSH -eq 1 ]] || { warn "durcissement SSH sauté (--no-ssh-hardening)"; return; }
    log "== 4. SSH durci : port $MP_SSH_PORT, clés uniquement, AllowUsers"
    local home keys
    home="$(getent passwd "$MP_ADMIN_SSH_USER" | cut -d: -f6)"
    keys="$home/.ssh/authorized_keys"
    [[ -s "$keys" ]] || die "aucune clé dans $keys : lancer d'abord scripts/ssh-keys.sh depuis le poste d'admin (sinon blocage !)"
    render_to "$INFRA/ssh/sshd_config.d/hardening.conf" /etc/ssh/sshd_config.d/10-marketpulse-hardening.conf 644
    sshd -t || die "configuration sshd invalide (rien n'a été redémarré)"
    # le port doit être ouvert AVANT le redémarrage si UFW est actif
    if ufw status | grep -q "Status: active"; then
        ufw allow from "$MP_LAN_CIDR" to any port "$MP_SSH_PORT" proto tcp comment 'SSH durci' >/dev/null
    fi
    # Ubuntu 24.04 : sshd est lancé par ssh.socket (port 22 figé dans le socket). On repasse au
    # service classique pour que « Port » de sshd_config soit respecté.
    if systemctl is-enabled ssh.socket >/dev/null 2>&1; then
        systemctl disable --now ssh.socket
        rm -f /etc/systemd/system/ssh.service.d/00-socket.conf
        systemctl daemon-reload
    fi
    systemctl enable ssh.service >/dev/null
    systemctl restart ssh.service
    ss -tlnp | grep -q ":$MP_SSH_PORT " || die "sshd n'écoute pas sur $MP_SSH_PORT"
    ok "SSH écoute sur $MP_SSH_PORT (tester depuis le poste AVANT de fermer cette session)"
}

# ----------------------------------------------------------------------------- 5. rôles (complétés tâche par tâche)
step_role() {
    log "== 5. rôle $ROLE"
    case "$ROLE" in
        collect) role_collect ;;
        compute) role_compute ;;
        web)     role_web ;;
        ops)     role_ops ;;
    esac
}

role_collect() { :; }
role_compute() { :; }
role_web()     { :; }
role_ops()     { :; }

# ----------------------------------------------------------------------------- main
log "Provisionnement de $VM_NAME ($ROLE) avec $MP_NETWORK_CONF_LOADED"
step_base
step_network
step_user
step_role
step_ssh
ok "$VM_NAME provisionnée. Journal : relancer ce script est sans danger (idempotent)."
