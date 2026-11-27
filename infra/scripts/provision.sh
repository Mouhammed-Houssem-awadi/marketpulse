#!/usr/bin/env bash
# =============================================================================
# provision.sh : installe une VM MarketPulse DE ZÉRO (Ubuntu Server 24.04). Idempotent.
#
# Usage (sur la VM, depuis une copie du dossier infra/) :
#   sudo ./infra/scripts/provision.sh <collect|compute|web|ops> [--no-ssh-hardening]
#
# Prérequis : VM créée par infra/kvm/create-vms.sh (utilisateur d'admin MP_ADMIN_SSH_USER avec ta clé SSH,
# IP fixe, accès Internet par le NAT libvirt).
# =============================================================================
set -euo pipefail
. "$(dirname "$0")/lib/common.sh"
require_root
load_network_conf

ROLE="${1:-}"
HARDEN_SSH=1
[[ "${2:-}" == "--no-ssh-hardening" ]] && HARDEN_SSH=0
case "$ROLE" in collect|compute|web|ops) ;; *) die "usage : $0 <collect|compute|web|ops> [--no-ssh-hardening]" ;; esac

export MP_VM_IP; MP_VM_IP="$(vm_ip "$ROLE")"
VM_NAME="vm-$ROLE"
INFRA="$MP_INFRA_DIR"
export DEBIAN_FRONTEND=noninteractive

# ----------------------------------------------------------------------------- utilitaires
render_to() {      # render_to <modèle> <destination> <mode>
    local tmp; tmp="$(mktemp)"
    render "$1" "$tmp"
    install -D -m "$3" "$tmp" "$2"
    rm -f "$tmp"
}
apt_install() {
    apt-get install -y --no-install-recommends "$@" >/dev/null
}

# ----------------------------------------------------------------------------- 1. système de base
step_base() {
    log "== 1. paquets de base, nom d'hôte, /etc/hosts"
    apt-get update -qq
    apt_install ca-certificates curl gnupg gettext-base rsync python3 ufw fail2ban python3-systemd rsyslog \
        logrotate prometheus-node-exporter openssh-server cron tzdata iproute2
    timedatectl set-timezone Africa/Tunis || true
    hostnamectl set-hostname "$VM_NAME"
    # bloc géré dans /etc/hosts (remplacé à chaque exécution)
    sed -i '/# BEGIN marketpulse/,/# END marketpulse/d' /etc/hosts
    cat >> /etc/hosts <<HOSTS
# BEGIN marketpulse
$MP_COLLECT_HOST $MP_COLLECT_NAME
$MP_COMPUTE_HOST $MP_COMPUTE_NAME
$MP_WEB_HOST $MP_WEB_NAME $MP_DOMAIN
$MP_OPS_HOST $MP_OPS_NAME
# END marketpulse
HOSTS
    ok "base installée ($VM_NAME, $MP_VM_IP)"
}

# ----------------------------------------------------------------------------- 2. réseau (IP fixe)
step_network() {
    log "== 2. IP fixe $MP_VM_IP sur $MP_MCAST_IFACE (netplan)"
    ip link show "$MP_MCAST_IFACE" >/dev/null 2>&1 || die "interface $MP_MCAST_IFACE absente (voir MP_MCAST_IFACE dans network.conf)"
    export MP_VM_MAC; MP_VM_MAC="$(cat "/sys/class/net/$MP_MCAST_IFACE/address")"
    # Le réseau est désormais géré par ce script : cloud-init ne doit plus le régénérer au démarrage
    if [[ -d /etc/cloud/cloud.cfg.d ]]; then
        echo 'network: {config: disabled}' > /etc/cloud/cloud.cfg.d/99-marketpulse-network.cfg
    fi
    # Une seule définition de l'interface : on la retire des autres fichiers (ex. 50-cloud-init.yaml)
    python3 - "$MP_MCAST_IFACE" <<'PY'
import glob, os, sys, yaml
iface = sys.argv[1]
for f in glob.glob("/etc/netplan/*.yaml"):
    if os.path.basename(f) == "60-marketpulse.yaml":
        continue
    with open(f) as fh:
        doc = yaml.safe_load(fh) or {}
    eth = (doc.get("network") or {}).get("ethernets") or {}
    if iface in eth:
        del eth[iface]
        with open(f, "w") as fh:
            yaml.safe_dump(doc, fh, default_flow_style=False)
        print(f"{iface} retiré de {f}")
PY
    rm -f /etc/netplan/60-marketpulse-hostonly.yaml   # ancien nom de ce fichier
    render_to "$INFRA/netplan/60-marketpulse.yaml" /etc/netplan/60-marketpulse.yaml 600
    netplan generate && netplan apply
    ok "réseau : $(ip -4 -o addr show dev "$MP_MCAST_IFACE" | awk '{print $4}'), passerelle $MP_GATEWAY_HOST"
}

# ----------------------------------------------------------------------------- 3. utilisateur et dossiers
step_user() {
    log "== 3. utilisateur de service 'marketpulse' (sans shell) et dossiers"
    if ! id marketpulse >/dev/null 2>&1; then
        useradd --system --no-create-home --home-dir /opt/marketpulse --shell /usr/sbin/nologin marketpulse
    fi
    install -d -m 755 -o root -g marketpulse /opt/marketpulse /opt/marketpulse/scripts
    install -d -m 750 -o root -g marketpulse /etc/marketpulse
    install -m 644 "$INFRA/env/network.conf" /etc/marketpulse/network.conf
    # scripts d'exploitation + bibliothèque
    install -d -m 755 /opt/marketpulse/scripts/lib /opt/marketpulse/infra
    install -m 755 "$INFRA"/scripts/*.sh /opt/marketpulse/scripts/
    install -m 644 "$INFRA"/scripts/lib/common.sh /opt/marketpulse/scripts/lib/common.sh
    # copie de référence de l'infra (configs, règles UFW...) sans aucun secret
    rsync -a --delete --exclude '*.env' "$INFRA/" /opt/marketpulse/infra/
    ok "utilisateur et dossiers prêts"
}

# Crée /etc/marketpulse/<nom>.env depuis l'exemple s'il n'existe pas (600, propriétaire marketpulse).
# 3e argument « soft » : renvoie 1 au lieu d'arrêter le script si des valeurs CHANGE_ME restent.
ensure_env() {
    local name="$1" dst="/etc/marketpulse/$1.env"
    local owner="${2:-marketpulse}" soft="${3:-}"
    if [[ ! -f "$dst" ]]; then
        install -m 600 -o "$owner" -g "$owner" "$INFRA/env/$name.env.example" "$dst"
    fi
    chown "$owner:$owner" "$dst"
    chmod 600 "$dst"
    if grep -q 'CHANGE_ME' "$dst"; then
        if [[ "$soft" == soft ]]; then
            warn "$dst contient encore CHANGE_ME : étape sautée (l'éditer puis relancer provision.sh)"
            return 1
        fi
        die "$dst contient des valeurs factices CHANGE_ME : l'éditer (sudo nano $dst) puis relancer provision.sh"
    fi
    if grep -q "'" "$dst"; then
        die "$dst : pas d'apostrophe (') dans les secrets"
    fi
}

# ----------------------------------------------------------------------------- 4. SSH durci
step_ssh() {
    [[ $HARDEN_SSH -eq 1 ]] || { warn "durcissement SSH sauté (--no-ssh-hardening)"; return; }
    log "== 7. SSH durci : port $MP_SSH_PORT, clés uniquement, AllowUsers"
    local home keys
    home="$(getent passwd "$MP_ADMIN_SSH_USER" | cut -d: -f6)"
    keys="$home/.ssh/authorized_keys"
    [[ -s "$keys" ]] || die "aucune clé dans $keys : lancer d'abord scripts/ssh-keys.sh depuis le poste d'admin (sinon blocage !)"
    render_to "$INFRA/ssh/sshd_config.d/hardening.conf" /etc/ssh/sshd_config.d/10-marketpulse-hardening.conf 644
    sshd -t || die "configuration sshd invalide (rien n'a été redémarré)"
    # le port doit être ouvert AVANT le redémarrage si UFW est actif
    if ufw status | grep -q "Status: active"; then
        ufw allow from "$MP_LAN_CIDR" to any port "$MP_SSH_PORT" proto tcp comment 'SSH durci' >/dev/null
    fi
    # Ubuntu 24.04 : sshd est lancé par ssh.socket (port 22 figé dans le socket). On repasse au
    # service classique pour que « Port » de sshd_config soit respecté.
    if systemctl is-enabled ssh.socket >/dev/null 2>&1; then
        systemctl disable --now ssh.socket
        rm -f /etc/systemd/system/ssh.service.d/00-socket.conf
        systemctl daemon-reload
    fi
    systemctl enable ssh.service >/dev/null
    systemctl restart ssh.service
    ss -tlnp | grep -q ":$MP_SSH_PORT " || die "sshd n'écoute pas sur $MP_SSH_PORT"
    ok "SSH écoute sur $MP_SSH_PORT (tester depuis le poste AVANT de fermer cette session)"
}

# ----------------------------------------------------------------------------- 5. rôles (complétés tâche par tâche)
step_role() {
    log "== 4. rôle $ROLE"
    case "$ROLE" in
        collect) role_collect ;;
        compute) role_compute ;;
        web)     role_web ;;
        ops)     role_ops ;;
    esac
}

ACTIVEMQ_VERSION=5.18.6
ACTIVEMQ_URL="https://archive.apache.org/dist/activemq/${ACTIVEMQ_VERSION}/apache-activemq-${ACTIVEMQ_VERSION}-bin.tar.gz"

install_java() {
    apt_install openjdk-17-jre-headless
    java -version 2>&1 | head -1
}

# install_unit <nom> : copie l'unité systemd du dépôt et l'active (le JAR arrive avec deploy.sh)
install_unit() {
    install -m 644 "$INFRA/systemd/$1.service" "/etc/systemd/system/$1.service"
    systemctl daemon-reload
    systemctl enable "$1" >/dev/null 2>&1
    if [[ -f "/opt/marketpulse/${2:-}" ]]; then
        systemctl restart "$1"
    else
        warn "$1 activé mais pas démarré : JAR absent, lancer deploy.sh depuis le poste d'admin"
    fi
}

# valeur d'une variable dans un fichier .env (sans le sourcer dans le shell courant)
env_value() {
    grep -E "^$2=" "$1" | tail -1 | cut -d= -f2-
}

role_collect() {
    install_java
    ensure_env collector
    install_unit mp-collector-finnhub collector.jar
}

install_postgresql() {
    apt_install postgresql
    systemctl enable --now postgresql >/dev/null
    local pwd; pwd="$(env_value /etc/marketpulse/compute.env MP_DB_PASSWORD)"
    # rôle et base créés ou mis à jour (idempotent) ; PostgreSQL n'écoute que sur localhost (défaut Ubuntu)
    sudo -u postgres psql -v ON_ERROR_STOP=1 -q <<SQL
DO \$\$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = '$MP_DB_USER') THEN
    CREATE ROLE $MP_DB_USER LOGIN;
  END IF;
END \$\$;
ALTER ROLE $MP_DB_USER WITH LOGIN PASSWORD '$pwd';
SQL
    if ! sudo -u postgres psql -tAc "SELECT 1 FROM pg_database WHERE datname='$MP_DB_NAME'" | grep -q 1; then
        sudo -u postgres createdb -O "$MP_DB_USER" "$MP_DB_NAME"
    fi
    ok "PostgreSQL : base $MP_DB_NAME, rôle $MP_DB_USER"
}

install_activemq() {
    if ! id activemq >/dev/null 2>&1; then
        useradd --system --no-create-home --home-dir /opt/activemq --shell /usr/sbin/nologin activemq
    fi
    if [[ ! -d "/opt/apache-activemq-$ACTIVEMQ_VERSION" ]]; then
        log "téléchargement d'ActiveMQ $ACTIVEMQ_VERSION (Apache, gratuit)"
        local tmp; tmp="$(mktemp -d)"
        curl -fsSL "$ACTIVEMQ_URL" -o "$tmp/amq.tgz"
        curl -fsSL "$ACTIVEMQ_URL.sha512" -o "$tmp/amq.tgz.sha512"
        (cd "$tmp" && echo "$(awk '{print $1}' amq.tgz.sha512)  amq.tgz" | sha512sum -c --quiet) \
            || die "somme SHA-512 d'ActiveMQ invalide"
        tar -xzf "$tmp/amq.tgz" -C /opt
        rm -rf "$tmp"
    fi
    ln -sfn "/opt/apache-activemq-$ACTIVEMQ_VERSION" /opt/activemq
    install -d -m 750 -o activemq -g activemq /var/lib/activemq
    render_to "$INFRA/activemq/activemq.xml" /opt/activemq/conf/activemq.xml 644
    local cred=/opt/activemq/conf/credentials.properties
    {
        echo "mp.jms.user=$(env_value /etc/marketpulse/compute.env MP_JMS_USER)"
        echo "mp.jms.password=$(env_value /etc/marketpulse/compute.env MP_JMS_PASSWORD)"
        echo "activemq.admin.password=$(env_value /etc/marketpulse/compute.env ACTIVEMQ_ADMIN_PASSWORD)"
    } > "$cred"
    chown activemq:activemq "$cred"
    chmod 600 "$cred"
    chown -R activemq:activemq "/opt/apache-activemq-$ACTIVEMQ_VERSION"
    install -m 644 "$INFRA/systemd/activemq.service" /etc/systemd/system/activemq.service
    systemctl daemon-reload
    systemctl enable activemq >/dev/null 2>&1
    systemctl restart activemq
    ok "ActiveMQ $ACTIVEMQ_VERSION (authentification obligatoire, port $MP_JMS_PORT)"
}

install_mail() {
    # mailutils (commande mail) -> msmtp (sendmail léger) -> relais SMTP Gmail (mot de passe d'application)
    apt_install mailutils msmtp msmtp-mta
    ensure_env mail root soft || return 0
    local f=/etc/marketpulse/mail.env
    umask 077
    cat > /etc/msmtprc <<MSMTP
# généré par provision.sh depuis /etc/marketpulse/mail.env (ne pas versionner)
defaults
auth on
tls on
tls_trust_file /etc/ssl/certs/ca-certificates.crt
syslog LOG_MAIL
account gmail
host $(env_value "$f" SMTP_HOST)
port $(env_value "$f" SMTP_PORT)
from $(env_value "$f" SMTP_USER)
user $(env_value "$f" SMTP_USER)
password $(env_value "$f" SMTP_APP_PASSWORD)
account default : gmail
MSMTP
    umask 022
    chmod 600 /etc/msmtprc
    ok "email : msmtp configuré (test : echo test | mail -s test \$(grep REPORT_TO $f | cut -d= -f2))"
}

role_compute() {
    install_java
    ensure_env compute
    install_postgresql
    install_activemq
    install_unit mp-compute compute.jar
    install_mail
}

install_nginx() {
    apt_install nginx openssl
    bash "$INFRA/nginx/gen-cert.sh"
    rm -f /etc/nginx/sites-enabled/default
    render_to "$INFRA/nginx/marketpulse.conf" /etc/nginx/sites-available/marketpulse.conf 644
    ln -sfn /etc/nginx/sites-available/marketpulse.conf /etc/nginx/sites-enabled/marketpulse.conf
    touch /var/log/nginx/marketpulse_access.log   # Fail2ban exige que le fichier existe
    nginx -t
    systemctl enable nginx >/dev/null 2>&1
    systemctl reload-or-restart nginx
    ok "Nginx HTTPS : https://$MP_DOMAIN (racine à importer dans le navigateur : /etc/ssl/marketpulse/ca.crt)"
}

role_web() {
    install_java
    ensure_env web
    install_unit mp-web web.jar
    install_nginx
}

install_prometheus() {
    apt_install prometheus
    render_to "$INFRA/prometheus/prometheus.yml" /etc/prometheus/prometheus.yml 644
    promtool check config /etc/prometheus/prometheus.yml >/dev/null || die "prometheus.yml invalide"
    # Prometheus n'écoute que localement : seul Grafana (même VM) l'interroge
    echo "ARGS=\"--web.listen-address=127.0.0.1:$MP_PROMETHEUS_PORT --storage.tsdb.retention.time=15d\"" > /etc/default/prometheus
    systemctl enable prometheus >/dev/null 2>&1
    systemctl restart prometheus
    ok "Prometheus : 4 cibles node_exporter"
}

install_grafana() {
    if [[ ! -f /etc/apt/sources.list.d/grafana.list ]]; then
        install -d -m 755 /etc/apt/keyrings
        curl -fsSL https://apt.grafana.com/gpg.key | gpg --dearmor --yes -o /etc/apt/keyrings/grafana.gpg
        echo "deb [signed-by=/etc/apt/keyrings/grafana.gpg] https://apt.grafana.com stable main" \
            > /etc/apt/sources.list.d/grafana.list
        apt-get update -qq
    fi
    apt_install grafana          # Grafana OSS (gratuit)
    ensure_env ops root
    render_to "$INFRA/grafana/provisioning/datasources/marketpulse.yaml" /etc/grafana/provisioning/datasources/marketpulse.yaml 640
    render_to "$INFRA/grafana/provisioning/dashboards/marketpulse.yaml" /etc/grafana/provisioning/dashboards/marketpulse.yaml 640
    chgrp grafana /etc/grafana/provisioning/datasources/marketpulse.yaml /etc/grafana/provisioning/dashboards/marketpulse.yaml
    install -d -m 755 -o grafana -g grafana /var/lib/grafana/dashboards/marketpulse
    render_to "$INFRA/grafana/dashboard.json" /var/lib/grafana/dashboards/marketpulse/dashboard.json 644
    render_to "$INFRA/grafana/grafana-server.override.conf" /etc/systemd/system/grafana-server.service.d/marketpulse.conf 644
    systemctl daemon-reload
    systemctl enable grafana-server >/dev/null 2>&1
    systemctl restart grafana-server
    # admin_password ne s'applique qu'à la création de la base : on l'impose à chaque provisionnement
    local pwd; pwd="$(env_value /etc/marketpulse/ops.env GF_SECURITY_ADMIN_PASSWORD)"
    sleep 5
    grafana cli --homepath /usr/share/grafana --config /etc/grafana/grafana.ini admin reset-admin-password "$pwd" >/dev/null 2>&1 \
        || warn "mot de passe admin Grafana non réinitialisé (le faire à la main)"
    ok "Grafana : https://$MP_DOMAIN/grafana/ (via Nginx de vm-web)"
}

role_ops() {
    install_prometheus
    install_grafana
}

# ----------------------------------------------------------------------------- 8. logs, cron, sauvegardes
step_logs() {
    log "== 5. Rsyslog, logrotate, cron"
    if [[ "$ROLE" == ops ]]; then
        install -d -m 750 -o syslog -g adm /var/log/remote
        # profil AppArmor de rsyslogd (s'il est actif) : autoriser l'écriture dans /var/log/remote
        if [[ -f /etc/apparmor.d/usr.sbin.rsyslogd ]]; then
            install -d /etc/apparmor.d/local
            grep -q '/var/log/remote' /etc/apparmor.d/local/usr.sbin.rsyslogd 2>/dev/null || \
                printf '/var/log/remote/ rw,\n/var/log/remote/** rw,\n' >> /etc/apparmor.d/local/usr.sbin.rsyslogd
            apparmor_parser -r /etc/apparmor.d/usr.sbin.rsyslogd 2>/dev/null || true
        fi
        render_to "$INFRA/rsyslog/server.conf" /etc/rsyslog.d/10-marketpulse-server.conf 644
        rm -f /etc/rsyslog.d/90-marketpulse-client.conf
    else
        render_to "$INFRA/rsyslog/client.conf" /etc/rsyslog.d/90-marketpulse-client.conf 644
    fi
    rsyslogd -N1 >/dev/null 2>&1 || die "configuration rsyslog invalide"
    systemctl restart rsyslog
    install -m 644 "$INFRA/logrotate/marketpulse" /etc/logrotate.d/marketpulse
    logrotate -d /etc/logrotate.d/marketpulse >/dev/null 2>&1 || warn "logrotate -d signale un problème"
    if [[ "$ROLE" == compute ]]; then
        install -m 644 "$INFRA/cron/marketpulse-compute" /etc/cron.d/marketpulse
    else
        install -m 644 "$INFRA/cron/marketpulse-healthcheck" /etc/cron.d/marketpulse
    fi
    ok "logs centralisés vers $MP_OPS_NAME:$MP_SYSLOG_PORT, cron installé"
}

step_backup() {
    case "$ROLE" in
        compute)
            log "== 6. clé SSH de sauvegarde (vm-compute -> vm-ops)"
            install -d -m 700 /root/.ssh
            [[ -f /root/.ssh/mp_backup_ed25519 ]] || \
                ssh-keygen -q -t ed25519 -N '' -C "mp-backup@$VM_NAME" -f /root/.ssh/mp_backup_ed25519
            install -d -m 700 /var/backups/marketpulse
            ok "clé publique à autoriser sur vm-ops (scripts/backup-keys.sh depuis le poste d'admin)"
            ;;
        ops)
            log "== 6. dépôt de sauvegardes $MP_BACKUP_DIR (utilisateur $MP_BACKUP_SSH_USER)"
            if ! id "$MP_BACKUP_SSH_USER" >/dev/null 2>&1; then
                # shell nécessaire pour exécuter la commande forcée rrsync ; mot de passe verrouillé
                useradd --create-home --shell /bin/sh "$MP_BACKUP_SSH_USER"
                passwd -l "$MP_BACKUP_SSH_USER" >/dev/null
            fi
            install -d -m 750 -o root -g "$MP_BACKUP_SSH_USER" "$MP_BACKUP_DIR"
            install -d -m 700 -o "$MP_BACKUP_SSH_USER" -g "$MP_BACKUP_SSH_USER" "$MP_BACKUP_DIR/$MP_COMPUTE_NAME"
            [[ -x /usr/bin/rrsync ]] || die "/usr/bin/rrsync absent (paquet rsync)"
            ok "dépôt prêt"
            ;;
    esac
}

# ----------------------------------------------------------------------------- 7. Fail2ban
step_fail2ban() {
    log "== 9. Fail2ban (sshd sur toutes les VMs, nginx-http-auth sur vm-web)"
    export MP_F2B_NGINX_ENABLED=false
    [[ "$ROLE" == web ]] && MP_F2B_NGINX_ENABLED=true
    render_to "$INFRA/fail2ban/jail.local" /etc/fail2ban/jail.local 644
    install -m 644 "$INFRA/fail2ban/filter.d/marketpulse-login.conf" /etc/fail2ban/filter.d/marketpulse-login.conf
    fail2ban-client -t >/dev/null || die "configuration Fail2ban invalide"
    systemctl enable fail2ban >/dev/null 2>&1
    systemctl restart fail2ban
    ok "Fail2ban actif : $(fail2ban-client status | grep 'Jail list' | cut -d: -f2)"
}

# ----------------------------------------------------------------------------- 6. pare-feu
step_firewall() {
    log "== 8. pare-feu UFW (rules-$ROLE.sh)"
    bash "$INFRA/ufw/rules-$ROLE.sh"
}

# ----------------------------------------------------------------------------- main
log "Provisionnement de $VM_NAME ($ROLE) avec $MP_NETWORK_CONF_LOADED"
step_base
step_network
step_user
step_role
step_logs
step_backup
step_ssh
step_firewall
step_fail2ban
ok "$VM_NAME provisionnée. Journal : relancer ce script est sans danger (idempotent)."
