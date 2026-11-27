#!/usr/bin/env bash
# UFW de vm-collect : SSH + node_exporter. Le multicast est SORTANT (autorisé par défaut).
set -euo pipefail
. "$(dirname "$0")/ufw-common.sh"
ufw_base
ufw_node_exporter
ufw_enable
