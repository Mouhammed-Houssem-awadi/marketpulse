#!/usr/bin/env bash
# Tâche 8 : crée les 4 VMs VirtualBox et le réseau host-only 10.10.0.0/24 SUR LE PC HÔTE.
# Idempotent : une VM ou un réseau qui existe déjà n'est pas recréé.
#
# Usage : ./create-vms.sh /chemin/ubuntu-24.04-live-server-amd64.iso
# Ensuite : installer Ubuntu Server dans chaque VM (voir docs/README.md), puis lancer provision.sh.
set -euo pipefail
. "$(dirname "$0")/../scripts/lib/common.sh"
load_network_conf

ISO="${1:-}"
if [[ -z "$ISO" || ! -r "$ISO" ]]; then
    cat >&2 <<'AIDE'
usage : ./create-vms.sh <chemin de l'ISO Ubuntu Server 24.04>
ISO officielle (≈ 3 Go) :
  wget -P ~/Téléchargements https://releases.ubuntu.com/24.04/ubuntu-24.04.5-live-server-amd64.iso
  (vérifier : cd ~/Téléchargements && wget -qO- https://releases.ubuntu.com/24.04/SHA256SUMS | grep live-server | sha256sum -c --ignore-missing)
AIDE
    die "ISO absente ou illisible : '${ISO}'"
fi
command -v VBoxManage >/dev/null || die "VBoxManage introuvable : sudo apt install virtualbox && sudo usermod -aG vboxusers \$USER (puis se reconnecter)"

HOSTONLY_IP="$MP_GATEWAY_HOST"   # IP de l'hôte sur le réseau host-only (10.10.0.1)
VM_DIR="${VM_DIR:-$HOME/VirtualBox VMs}"

# --- 1. Réseau host-only (une interface vboxnetN avec 10.10.0.1/24, sans DHCP : IPs fixes) ---
IF_NAME="$(VBoxManage list hostonlyifs | awk -v ip="$HOSTONLY_IP" '/^Name:/{n=$2} /^IPAddress:/{if($2==ip)print n}')"
if [[ -z "$IF_NAME" ]]; then
    log "création de l'interface host-only"
    IF_NAME="$(VBoxManage hostonlyif create | sed -n "s/.*'\(.*\)'.*/\1/p")"
    VBoxManage hostonlyif ipconfig "$IF_NAME" --ip "$HOSTONLY_IP" --netmask 255.255.255.0
fi
ok "réseau host-only : $IF_NAME ($HOSTONLY_IP/24)"
# VirtualBox >= 6.1.28 sous Linux : 10.10.0.0/24 doit être autorisé dans /etc/vbox/networks.conf
if [[ -f /etc/vbox/networks.conf ]] && ! grep -qF "$MP_LAN_CIDR" /etc/vbox/networks.conf; then
    warn "ajouter la ligne '* $MP_LAN_CIDR' dans /etc/vbox/networks.conf (sudo), puis relancer"
fi

# --- 2. Les 4 VMs : nom, RAM (Mo) ---
create_vm() {
    local name="$1" ram="$2"
    if VBoxManage showvminfo "$name" >/dev/null 2>&1; then
        ok "$name existe déjà"
        return
    fi
    log "création de $name ($ram Mo, 1 vCPU, 12 Go)"
    VBoxManage createvm --name "$name" --ostype Ubuntu_64 --register
    VBoxManage modifyvm "$name" --memory "$ram" --cpus 1 --ioapic on \
        --nic1 nat \
        --nic2 hostonly --hostonlyadapter2 "$IF_NAME" --nicpromisc2 allow-all \
        --audio-driver none --graphicscontroller vmsvga
    VBoxManage createmedium disk --filename "$VM_DIR/$name/$name.vdi" --size 12288
    VBoxManage storagectl "$name" --name SATA --add sata --controller IntelAhci
    VBoxManage storageattach "$name" --storagectl SATA --port 0 --device 0 --type hdd --medium "$VM_DIR/$name/$name.vdi"
    VBoxManage storageattach "$name" --storagectl SATA --port 1 --device 0 --type dvddrive --medium "$ISO"
}

create_vm "$MP_COLLECT_NAME" 1024
create_vm "$MP_COMPUTE_NAME" 1536   # ActiveMQ + PostgreSQL + JVM
create_vm "$MP_WEB_NAME" 1024
create_vm "$MP_OPS_NAME" 1536       # Prometheus + Grafana

cat <<MSG

Étapes suivantes (détail dans docs/README.md) :
  1. démarrer chaque VM, installer Ubuntu Server 24.04 (OpenSSH coché, utilisateur ${MP_ADMIN_SSH_USER}) ;
  2. carte 1 (enp0s3) = NAT/DHCP pour Internet, carte 2 (enp0s8) = host-only, IP fixe posée par provision.sh ;
  3. éjecter l'ISO : VBoxManage storageattach <vm> --storagectl SATA --port 1 --device 0 --medium emptydrive
MSG
