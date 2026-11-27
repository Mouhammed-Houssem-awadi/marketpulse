#!/usr/bin/env bash
# UFW de vm-web : HTTPS 443 et HTTP 80 (redirection 301), ticks + heartbeats multicast depuis
# vm-collect, SSH, node_exporter. Javalin (7070) écoute sur 127.0.0.1 : jamais exposé.
set -euo pipefail
. "$(dirname "$0")/ufw-common.sh"
ufw_base
ufw_node_exporter
"${UFW[@]}" allow proto tcp from any to any port 443 comment 'HTTPS dashboard (Nginx)'
"${UFW[@]}" allow proto tcp from any to any port 80 comment 'HTTP -> 301 HTTPS'
ufw_multicast_in "$MP_TICK_GROUP" "$MP_TICK_PORT" 'ticks multicast (vm-collect)'
ufw_multicast_in "$MP_HB_GROUP" "$MP_HB_PORT" 'heartbeats multicast (vm-collect)'
ufw_enable
