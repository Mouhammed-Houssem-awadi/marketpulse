#!/usr/bin/env bash
# Tâche 12 : certificat HTTPS auto-signé avec OpenSSL (sur vm-web, appelé par provision.sh).
# Une petite autorité racine auto-signée (« MarketPulse Demo CA ») signe le certificat du site.
# Importer /etc/ssl/marketpulse/ca.crt dans le navigateur de démo => cadenas sans avertissement.
# Idempotent : ne régénère rien si les fichiers existent (sauf --force).
set -euo pipefail
. "$(dirname "$0")/../scripts/lib/common.sh"
load_network_conf

DIR="${CERT_DIR:-/etc/ssl/marketpulse}"
[[ "${1:-}" == "--force" ]] && rm -f "$DIR"/*.crt "$DIR"/*.key "$DIR"/*.srl
if [[ -f "$DIR/marketpulse.crt" && -f "$DIR/marketpulse.key" ]]; then
    ok "certificat déjà présent : $DIR/marketpulse.crt (--force pour le refaire)"
    exit 0
fi
install -d -m 755 "$DIR"
umask 077

log "autorité racine auto-signée (10 ans)"
openssl req -x509 -newkey rsa:3072 -nodes -days 3650 -sha256 \
    -keyout "$DIR/ca.key" -out "$DIR/ca.crt" \
    -subj "/C=TN/O=MarketPulse/CN=MarketPulse Demo CA" \
    -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
    -addext "keyUsage=critical,keyCertSign,cRLSign" 2>/dev/null

log "certificat du site ${MP_DOMAIN} (825 jours)"
openssl req -newkey rsa:2048 -nodes -sha256 \
    -keyout "$DIR/marketpulse.key" -out "$DIR/marketpulse.csr" \
    -subj "/C=TN/O=MarketPulse/CN=${MP_DOMAIN}" 2>/dev/null
cat > "$DIR/ext.cnf" <<EXT
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:${MP_DOMAIN},IP:${MP_WEB_HOST}
EXT
openssl x509 -req -in "$DIR/marketpulse.csr" -CA "$DIR/ca.crt" -CAkey "$DIR/ca.key" -CAcreateserial \
    -days 825 -sha256 -extfile "$DIR/ext.cnf" -out "$DIR/marketpulse.crt" 2>/dev/null
rm -f "$DIR/marketpulse.csr" "$DIR/ext.cnf"
chmod 600 "$DIR"/*.key
chmod 644 "$DIR"/*.crt
openssl verify -CAfile "$DIR/ca.crt" "$DIR/marketpulse.crt"
ok "certificat créé : $DIR/marketpulse.crt ; à importer dans le navigateur : $DIR/ca.crt"
