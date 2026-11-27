#!/usr/bin/env bash
# UFW de vm-ops : syslog 514 depuis le LAN, Grafana 3000 UNIQUEMENT depuis vm-web (proxy Nginx),
# SSH (sauvegardes rsync incluses). Prometheus (9090) et son node_exporter restent locaux.
set -euo pipefail
. "$(dirname "$0")/ufw-common.sh"
ufw_base
"${UFW[@]}" allow proto tcp from "$MP_LAN_CIDR" to any port "$MP_SYSLOG_PORT" comment 'rsyslog TCP (LAN)'
"${UFW[@]}" allow proto udp from "$MP_LAN_CIDR" to any port "$MP_SYSLOG_PORT" comment 'rsyslog UDP (LAN)'
"${UFW[@]}" allow proto tcp from "$MP_WEB_HOST" to any port "$MP_GRAFANA_PORT" comment 'Grafana (Nginx vm-web)'
ufw_enable
