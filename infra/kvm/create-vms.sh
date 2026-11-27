#!/usr/bin/env bash
# =============================================================================
# create-vms.sh : crée le réseau libvirt et les 4 VMs KVM de MarketPulse SUR LE PC HÔTE (Linux). Idempotent.
#
#   sudo ./infra/kvm/create-vms.sh            # crée ce qui manque (réseau, image, VMs) puis attend SSH
#   DRY_RUN=1 ./infra/kvm/create-vms.sh    # sans root : génère les fichiers cloud-init dans ./kvm-dry-run et
#                                          # affiche les commandes, sans rien créer
#   sudo MP_CONSOLE_PASSWORD='...' ./infra/kvm/create-vms.sh
#        (optionnel) mot de passe de secours pour `virsh console` ; SSH reste par clé uniquement
#
# Aucune installation manuelle d'Ubuntu : image cloud officielle Ubuntu 24.04 (~600 Mo, somme SHA-256
# vérifiée) + cloud-init (nom, IP fixe, utilisateur d'admin avec ta clé SSH). Disques en qcow2 « overlay »
# (seules les différences avec l'image de base occupent de la place).
# Prérequis : sudo apt install qemu-system-x86 qemu-utils libvirt-daemon-system virtinst genisoimage
# =============================================================================
set -euo pipefail
. "$(dirname "$0")/../scripts/lib/common.sh"
load_network_conf
DRY="${DRY_RUN:-0}"

KVM_DIR="$(cd "$(dirname "$0")" && pwd)"
if [[ "$DRY" == 1 ]]; then
    ADMIN="$(id -un)"
    log "DRY_RUN : aucun changement, fichiers générés dans ./kvm-dry-run"
else
    require_root
    ADMIN="${SUDO_USER:-}"
    [[ -n "$ADMIN" && "$ADMIN" != root ]] || die "lancer avec sudo depuis ton compte (pas en root direct) : la clé SSH est créée chez toi"
fi
ADMIN_HOME="$(getent passwd "$ADMIN" | cut -d: -f6)"
KEY="$ADMIN_HOME/.ssh/marketpulse_ed25519"
IMG_DIR=/var/lib/libvirt/images/marketpulse
BASE_URL=https://cloud-images.ubuntu.com/noble/current
BASE_IMG=noble-server-cloudimg-amd64.img
DISK_GB=12
VIRSH=(virsh -c qemu:///system)

# --- 0. prérequis ---
if [[ "$DRY" != 1 ]]; then
[[ -e /dev/kvm ]] || die "/dev/kvm absent : activer la virtualisation (VT-x/AMD-V) dans le BIOS"
for c in virsh virt-install qemu-img; do
    command -v "$c" >/dev/null || die "$c absent : sudo apt install qemu-system-x86 qemu-utils libvirt-daemon-system virtinst genisoimage"
done
command -v genisoimage >/dev/null || command -v xorrisofs >/dev/null || die "genisoimage ou xorriso requis"
systemctl is-active --quiet libvirtd 2>/dev/null || systemctl is-active --quiet virtqemud.socket 2>/dev/null \
    || systemctl start libvirtd 2>/dev/null || true
fi

# --- 1. clé SSH de l'admin (sur le poste) ---
if [[ "$DRY" == 1 ]]; then
    PUBKEY="$(cat "$KEY.pub" 2>/dev/null || echo 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDRYRUNCLEFDTIVEDRYRUNCLEFDTIVEDRYRUNCLE dry-run')"
else
if [[ ! -f "$KEY" ]]; then
    log "création de la clé SSH $KEY"
    sudo -u "$ADMIN" -H mkdir -p "$ADMIN_HOME/.ssh"
    sudo -u "$ADMIN" -H ssh-keygen -q -t ed25519 -a 100 -N '' -f "$KEY" -C "marketpulse-admin@$(hostname)"
fi
PUBKEY="$(cat "$KEY.pub")"
sudo -u "$ADMIN" -H bash -c ". '$MP_LIB_DIR/common.sh'; load_network_conf; write_ssh_config '$KEY'"
fi

# --- 2. réseau libvirt + hook (multicast, cohabitation avec Docker) ---
if [[ "$DRY" == 1 ]]; then
    tmp="$PWD/kvm-dry-run"; rm -rf "$tmp"; mkdir -p "$tmp"
    render "$KVM_DIR/network.xml" "$tmp/network.xml"
else
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
if ! "${VIRSH[@]}" net-info "$MP_LIBVIRT_NETWORK" >/dev/null 2>&1; then
    log "création du réseau libvirt $MP_LIBVIRT_NETWORK ($MP_GATEWAY_HOST/$MP_LAN_PREFIX, NAT, sans DHCP)"
    render "$KVM_DIR/network.xml" "$tmp/network.xml"
    "${VIRSH[@]}" net-define "$tmp/network.xml" >/dev/null
fi
HOOK=/etc/libvirt/hooks/network
if [[ -f "$HOOK" ]] && ! grep -q "MarketPulse" "$HOOK"; then
    warn "$HOOK existe déjà (autre usage) : non modifié ; ajouter à la main le contenu de kvm/libvirt-network-hook"
else
    install -d -m 755 /etc/libvirt/hooks
    sed -e "s/__MP_LIBVIRT_NETWORK__/$MP_LIBVIRT_NETWORK/" -e "s/__MP_LIBVIRT_BRIDGE__/$MP_LIBVIRT_BRIDGE/" \
        "$KVM_DIR/libvirt-network-hook" > "$HOOK"
    chmod 755 "$HOOK"
fi
"${VIRSH[@]}" net-autostart "$MP_LIBVIRT_NETWORK" >/dev/null
if ! "${VIRSH[@]}" net-list --name | grep -qx "$MP_LIBVIRT_NETWORK"; then
    "${VIRSH[@]}" net-start "$MP_LIBVIRT_NETWORK" >/dev/null
fi
# le hook n'est pris en compte qu'après redémarrage du démon : on l'applique aussi maintenant
"$HOOK" "$MP_LIBVIRT_NETWORK" started
ok "réseau $MP_LIBVIRT_NETWORK actif (pont $MP_LIBVIRT_BRIDGE, snooping multicast $(cat "/sys/class/net/$MP_LIBVIRT_BRIDGE/bridge/multicast_snooping"))"

# --- 3. image cloud Ubuntu 24.04 (téléchargée une seule fois, vérifiée) ---
install -d -m 755 "$IMG_DIR"
if [[ ! -f "$IMG_DIR/$BASE_IMG" ]]; then
    log "téléchargement de l'image cloud Ubuntu 24.04 (~600 Mo)"
    curl -fL --progress-bar "$BASE_URL/$BASE_IMG" -o "$IMG_DIR/$BASE_IMG.part"
    expected="$(curl -fsSL "$BASE_URL/SHA256SUMS" | awk -v f="*$BASE_IMG" '$2 == f || $2 == substr(f, 2) {print $1}')"
    [[ -n "$expected" ]] || die "somme SHA-256 introuvable"
    echo "$expected  $IMG_DIR/$BASE_IMG.part" | sha256sum -c --quiet || die "image corrompue (SHA-256)"
    mv "$IMG_DIR/$BASE_IMG.part" "$IMG_DIR/$BASE_IMG"
fi
ok "image de base : $IMG_DIR/$BASE_IMG"
fi

# --- 4. les 4 VMs : nom, RAM (Mo) ---
create_vm() {
    local role="$1" ram="$2"
    local name="vm-$role" ip mac seed disk
    ip="$(vm_ip "$role")"
    mac="$(printf '52:54:00:10:00:%02x' "${ip##*.}")"
    if [[ "$DRY" != 1 ]] && "${VIRSH[@]}" dominfo "$name" >/dev/null 2>&1; then
        ok "$name existe déjà ($ip)"
        return
    fi
    log "création de $name ($ip, $mac, $ram Mo, 1 vCPU, ${DISK_GB} Go)"
    disk="$IMG_DIR/$name.qcow2"
    seed="$IMG_DIR/$name-seed.iso"
    [[ "$DRY" == 1 ]] && seed="$tmp/$name-seed.iso"
    [[ "$DRY" == 1 ]] || qemu-img create -q -f qcow2 -F qcow2 -b "$IMG_DIR/$BASE_IMG" "$disk" "${DISK_GB}G"

    # cloud-init : réseau (même modèle netplan que provision.sh), identité, utilisateur d'admin
    local d="$tmp/$name"; mkdir -p "$d"
    MP_VM_IP="$ip" MP_VM_MAC="$mac" render "$MP_INFRA_DIR/netplan/60-marketpulse.yaml" "$d/network-config"
    printf 'instance-id: %s-%s\nlocal-hostname: %s\n' "$name" "$(date +%s)" "$name" > "$d/meta-data"
    local pw_lines="    lock_passwd: true"
    if [[ -n "${MP_CONSOLE_PASSWORD:-}" ]]; then
        pw_lines="    lock_passwd: false
    passwd: \"$(openssl passwd -6 "$MP_CONSOLE_PASSWORD")\""
    fi
    cat > "$d/user-data" <<UD
#cloud-config
hostname: $name
manage_etc_hosts: false
timezone: Africa/Tunis
ssh_pwauth: false
disable_root: true
users:
  - name: $MP_ADMIN_SSH_USER
    gecos: MarketPulse admin
    groups: [sudo, adm, systemd-journal]
    shell: /bin/bash
    sudo: "ALL=(ALL) NOPASSWD:ALL"
$pw_lines
    ssh_authorized_keys:
      - $PUBKEY
package_update: false
UD
    if command -v genisoimage >/dev/null; then
        genisoimage -quiet -output "$seed" -volid cidata -joliet -rock "$d/user-data" "$d/meta-data" "$d/network-config"
    else
        xorrisofs -quiet -output "$seed" -volid cidata -joliet -rock "$d/user-data" "$d/meta-data" "$d/network-config"
    fi

    local run=()
    [[ "$DRY" == 1 ]] && run=(echo "    [dry-run]")
    "${run[@]}" virt-install --connect qemu:///system --name "$name" --memory "$ram" --vcpus 1 \
        --machine q35 --cpu host-passthrough --osinfo detect=on,require=off \
        --disk "path=$disk,format=qcow2,bus=virtio" --disk "path=$seed,device=cdrom" \
        --network "network=$MP_LIBVIRT_NETWORK,model=virtio,mac=$mac" \
        --graphics none --console pty,target_type=serial --import --noautoconsole --autostart
    ok "$name démarrée"
}

create_vm compute 1536   # ActiveMQ + PostgreSQL + JVM
create_vm ops     1536   # Prometheus + Grafana
create_vm web     1024
create_vm collect 1024

if [[ "$DRY" == 1 ]]; then
    ok "DRY_RUN terminé : $tmp"
    exit 0
fi

# --- 5. attente de SSH (premier démarrage : cloud-init ~1 min) ---
log "attente de SSH sur les 4 VMs (port 22 avant durcissement, ou $MP_SSH_PORT après)"
for role in collect compute web ops; do
    ip="$(vm_ip "$role")"
    for _ in $(seq 1 60); do
        if timeout 2 bash -c "</dev/tcp/$ip/22" 2>/dev/null || timeout 2 bash -c "</dev/tcp/$ip/$MP_SSH_PORT" 2>/dev/null; then
            ok "vm-$role ($ip) joignable"
            continue 2
        fi
        sleep 3
    done
    warn "vm-$role ($ip) ne répond pas en SSH : sudo virsh console vm-$role"
done

cat <<MSG

Étape suivante (détail : docs/README.md §4-5), pour chaque VM :
  scp -P 22 -i $KEY -r infra $MP_ADMIN_SSH_USER@<ip>:~/      puis    ssh -p 22 -i $KEY $MP_ADMIN_SSH_USER@<ip>
  (renseigner /etc/marketpulse/*.env)                         puis    sudo ./infra/scripts/provision.sh <rôle>
État : sudo virsh list --all  |  console de secours : sudo virsh console vm-<rôle> (sortie : Ctrl+])
MSG
