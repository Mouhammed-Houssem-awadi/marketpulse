#!/usr/bin/env bash
# Tâche 12 : sur le POSTE DE DÉMO (Linux), ajoute « 10.10.0.13 marketpulse.local » dans /etc/hosts
# et récupère la racine du certificat pour l'importer dans le navigateur. Idempotent.
# Windows : éditer C:\Windows\System32\drivers\etc\hosts en administrateur (même ligne).
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

LINE="$MP_WEB_HOST $MP_DOMAIN"
if grep -qE "^[0-9.]+\s+$MP_DOMAIN(\s|$)" /etc/hosts; then
    sudo sed -i -E "s/^[0-9.]+\s+$MP_DOMAIN(\s|$).*/$LINE/" /etc/hosts
else
    echo "$LINE" | sudo tee -a /etc/hosts >/dev/null
fi
ok "/etc/hosts : $LINE"

mp_ssh web "cat /etc/ssl/marketpulse/ca.crt" > ./marketpulse-ca.crt
ok "racine récupérée : ./marketpulse-ca.crt"
cat <<MSG
Importer la racine pour avoir le cadenas sans avertissement :
  - Firefox : Paramètres > Vie privée et sécurité > Certificats > Afficher les certificats > Autorités > Importer
              (cocher « Confirmer cette AC pour identifier des sites web »)
  - Chrome/Chromium (Linux) : certutil -d sql:\$HOME/.pki/nssdb -A -t "C,," -n MarketPulse -i marketpulse-ca.crt
  - Système (Ubuntu) : sudo cp marketpulse-ca.crt /usr/local/share/ca-certificates/ && sudo update-ca-certificates
Puis ouvrir https://$MP_DOMAIN
MSG
