#!/usr/bin/env bash
# destroy-vms.sh : supprime les 4 VMs KVM de MarketPulse (disques compris) pour repartir de zéro.
#   sudo ./infra/kvm/destroy-vms.sh          VMs seulement
#   sudo ./infra/kvm/destroy-vms.sh --all    VMs + réseau libvirt + hook + image de base
set -euo pipefail
. "$(dirname "$0")/../scripts/lib/common.sh"
require_root
load_network_conf
VIRSH=(virsh -c qemu:///system)
IMG_DIR=/var/lib/libvirt/images/marketpulse

read -r -p "Supprimer DÉFINITIVEMENT les VMs MarketPulse et leurs disques ? Taper OUI : " a
[[ "$a" == OUI ]] || die "abandon"
for role in collect compute web ops; do
    name="vm-$role"
    "${VIRSH[@]}" dominfo "$name" >/dev/null 2>&1 || continue
    "${VIRSH[@]}" destroy "$name" >/dev/null 2>&1 || true
    "${VIRSH[@]}" undefine "$name" --nvram --remove-all-storage >/dev/null 2>&1 \
        || "${VIRSH[@]}" undefine "$name" --remove-all-storage >/dev/null
    rm -f "$IMG_DIR/$name.qcow2" "$IMG_DIR/$name-seed.iso"
    ok "$name supprimée"
done
if [[ "${1:-}" == --all ]]; then
    "${VIRSH[@]}" net-destroy "$MP_LIBVIRT_NETWORK" >/dev/null 2>&1 || true
    "${VIRSH[@]}" net-undefine "$MP_LIBVIRT_NETWORK" >/dev/null 2>&1 || true
    grep -q MarketPulse /etc/libvirt/hooks/network 2>/dev/null && rm -f /etc/libvirt/hooks/network
    rm -rf "$IMG_DIR"
    ok "réseau, hook et image de base supprimés"
fi
