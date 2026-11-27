#!/usr/bin/env bash
# Tâche 8 : vérifie que le multicast passe entre les VMs (réseau host-only, pas NAT).
#   sur vm-compute et vm-web :  ./test-multicast.sh recv     (attend 20 s)
#   sur vm-collect          :  ./test-multicast.sh send     (envoie 20 trames)
# Groupe/port/interface lus dans network.conf ; surcharge possible : GROUP=239.1.1.250 PORT=5999 ./test-multicast.sh ...
# (avec UFW actif, garder le groupe/port réels : seuls ceux-là sont autorisés)
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

MODE="${1:-}"
GROUP="${GROUP:-$MP_TICK_GROUP}"
PORT="${PORT:-$MP_TICK_PORT}"
IFACE="${MP_MCAST_IFACE}"
command -v python3 >/dev/null || die "python3 requis"
IFACE_IP="$(ip -4 -o addr show dev "$IFACE" 2>/dev/null | awk '{print $4}' | cut -d/ -f1 | head -1)"
[[ -n "$IFACE_IP" ]] || die "pas d'IPv4 sur $IFACE (vérifier netplan)"
log "groupe $GROUP:$PORT via $IFACE ($IFACE_IP), TTL $MP_MCAST_TTL"

case "$MODE" in
    send)
        python3 - "$GROUP" "$PORT" "$IFACE_IP" "$MP_MCAST_TTL" <<'PY'
import socket, sys, time
g, p, ip, ttl = sys.argv[1], int(sys.argv[2]), sys.argv[3], int(sys.argv[4])
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, ttl)
s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(ip))
host = socket.gethostname()
for i in range(1, 21):
    s.sendto(f"TEST|{host}|{i}".encode(), (g, p))
    print(f"envoyé TEST|{host}|{i}", flush=True)
    time.sleep(0.5)
PY
        ok "20 trames envoyées"
        ;;
    recv)
        python3 - "$GROUP" "$PORT" "$IFACE_IP" <<'PY'
import socket, struct, sys, time
g, p, ip = sys.argv[1], int(sys.argv[2]), sys.argv[3]
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(("", p))
s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, struct.pack("4s4s", socket.inet_aton(g), socket.inet_aton(ip)))
s.settimeout(1.0)
end, n = time.time() + 20, 0
while time.time() < end:
    try:
        data, addr = s.recvfrom(512)
    except socket.timeout:
        continue
    n += 1
    print(f"reçu de {addr[0]} : {data.decode(errors='replace')}", flush=True)
print(f"TOTAL reçu : {n}")
sys.exit(0 if n > 0 else 1)
PY
        ok "multicast reçu"
        ;;
    *)
        die "usage : $0 send|recv"
        ;;
esac
