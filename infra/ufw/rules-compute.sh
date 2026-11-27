#!/usr/bin/env bash
# UFW de vm-compute : RMI 1099 + 1100 et JMS 61616 UNIQUEMENT depuis vm-web (moindre privilège),
# flux de ticks multicast depuis vm-collect, SSH, node_exporter.
# PostgreSQL (5432) n'est pas ouvert : il n'écoute que sur localhost.
set -euo pipefail
. "$(dirname "$0")/ufw-common.sh"
ufw_base
ufw_node_exporter
"${UFW[@]}" allow proto tcp from "$MP_WEB_HOST" to any port "$MP_RMI_REGISTRY_PORT" comment 'RMI registry (vm-web)'
"${UFW[@]}" allow proto tcp from "$MP_WEB_HOST" to any port "$MP_RMI_OBJECT_PORT" comment 'RMI objets exportés (vm-web)'
"${UFW[@]}" allow proto tcp from "$MP_WEB_HOST" to any port "$MP_JMS_PORT" comment 'JMS ActiveMQ (vm-web)'
ufw_multicast_in "$MP_TICK_GROUP" "$MP_TICK_PORT" 'ticks multicast (vm-collect)'
ufw_enable
