#!/usr/bin/env bash
# Base commune des règles UFW MarketPulse (sourcée par rules-<vm>.sh).
# Politique : tout refuser en entrée, tout autoriser en sortie, puis ouvrir le strict nécessaire
# (tableau des ports de CLAUDE.md, section 5). DRY_RUN=1 : affiche les règles sans les appliquer.
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/../scripts/lib/common.sh"
load_network_conf

UFW=(ufw)
if [[ "${DRY_RUN:-0}" == 1 ]]; then
    UFW=(ufw --dry-run)
    log "DRY_RUN : aucune règle appliquée"
else
    require_root
fi

ufw_base() {
    log "réinitialisation des règles (idempotent : on repart toujours de zéro)"
    if [[ "${DRY_RUN:-0}" != 1 ]]; then
        ufw --force reset >/dev/null
        # ufw reset garde des copies *.rules.<date> : on les nettoie
        find /etc/ufw -maxdepth 1 -name '*.rules.[0-9]*' -delete
    fi
    "${UFW[@]}" default deny incoming
    "${UFW[@]}" default allow outgoing
    "${UFW[@]}" logging low
    # SSH durci, uniquement depuis le réseau host-only (poste d'admin = 10.10.0.1)
    "${UFW[@]}" allow proto tcp from "$MP_LAN_CIDR" to any port "$MP_SSH_PORT" comment 'SSH durci'
    # Transition : si sshd écoute encore sur 22 (durcissement pas encore fait), ne pas se bloquer
    if [[ "$MP_SSH_PORT" != 22 ]] && ss -tln 2>/dev/null | grep -qE '[:.]22\s'; then
        warn "sshd écoute encore sur 22 : port 22 ouvert temporairement (relancer ce script après le durcissement)"
        "${UFW[@]}" allow proto tcp from "$MP_LAN_CIDR" to any port 22 comment 'SSH temporaire'
    fi
}

# node_exporter : scrapé par Prometheus depuis vm-ops uniquement
ufw_node_exporter() {
    "${UFW[@]}" allow proto tcp from "$MP_OPS_HOST" to any port "$MP_NODE_EXPORTER_PORT" comment 'node_exporter (Prometheus vm-ops)'
}

# réception du multicast émis par vm-collect : ufw_multicast_in <groupe> <port> <commentaire>
ufw_multicast_in() {
    "${UFW[@]}" allow proto udp from "$MP_COLLECT_HOST" to "$1" port "$2" comment "$3"
}

ufw_enable() {
    if [[ "${DRY_RUN:-0}" == 1 ]]; then
        return
    fi
    ufw --force enable >/dev/null
    systemctl enable ufw >/dev/null 2>&1 || true
    ufw status numbered
    ok "pare-feu actif"
}
