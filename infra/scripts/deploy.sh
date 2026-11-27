#!/usr/bin/env bash
# =============================================================================
# deploy.sh : build Maven + scp des JAR + installation des unités + redémarrage des services.
# À lancer depuis le POSTE D'ADMIN (racine du dépôt ou n'importe où) :
#   ./infra/scripts/deploy.sh [all|collect|compute|web] [--skip-tests]
# Prérequis : clés SSH installées (ssh-keys.sh), VMs provisionnées (provision.sh), Maven + JDK 17.
# =============================================================================
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
load_network_conf

TARGET="${1:-all}"
MVN_ARGS=(-q package)
[[ "${2:-}" == "--skip-tests" ]] && MVN_ARGS+=(-DskipTests)
APP_DIR="$MP_INFRA_DIR/../app"
UNITS="$MP_INFRA_DIR/systemd"

case "$TARGET" in all|collect|compute|web) ;; *) die "usage : $0 [all|collect|compute|web] [--skip-tests]" ;; esac
command -v mvn >/dev/null || die "Maven absent (sudo apt install maven)"

log "== build Maven (${MVN_ARGS[*]})"
(cd "$APP_DIR" && mvn "${MVN_ARGS[@]}")
ok "JAR construits"

# deploy_one <vm> <module> <service>
deploy_one() {
    local vm="$1" module="$2" service="$3"
    local jar="$APP_DIR/$module/target/$module.jar"
    [[ -f "$jar" ]] || die "$jar introuvable"
    log "== $module -> vm-$vm ($(vm_ip "$vm"))"
    mp_scp "$vm" "$jar" "$UNITS/$service.service" /tmp/
    # sudo -n : l'admin doit pouvoir faire sudo (mot de passe demandé si besoin grâce à -t)
    ssh -t -p "$MP_SSH_PORT" "${MP_ADMIN_SSH_USER}@$(vm_ip "$vm")" "set -e
        sudo install -m 644 -o root -g marketpulse /tmp/$module.jar /opt/marketpulse/$module.jar
        sudo install -m 644 /tmp/$service.service /etc/systemd/system/$service.service
        rm -f /tmp/$module.jar /tmp/$service.service
        sudo systemctl daemon-reload
        sudo systemctl enable $service >/dev/null 2>&1
        sudo systemctl restart $service
        sleep 3
        systemctl is-active $service"
    ok "$service actif sur vm-$vm"
}

[[ "$TARGET" == all || "$TARGET" == compute ]] && deploy_one compute compute mp-compute
[[ "$TARGET" == all || "$TARGET" == web ]]     && deploy_one web web mp-web
[[ "$TARGET" == all || "$TARGET" == collect ]] && deploy_one collect collector mp-collector-finnhub
ok "déploiement terminé. Suivre les logs : ssh vm-collect journalctl -fu mp-collector-finnhub"
