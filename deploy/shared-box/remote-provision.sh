#!/usr/bin/env bash
# Runs ON the EC2 box (Ubuntu 24.04) as root. Called by redeploy.sh — don't run by hand
# unless you've already copied /tmp/deploy/* up.
#
# Layout on one box:
#   Nginx :80/:443
#     ├── $NT_DOMAINS  -> 127.0.0.1:8080  Narayan Travels (DB = Supabase, remote)
#     └── $US_DOMAIN   -> 127.0.0.1:8081  URL Shortener   (DB = local Postgres + local Redis)
#
# Safe to re-run: existing secrets, DB and HTTPS-enabled nginx configs are kept.
set -euo pipefail

: "${NT_DOMAINS:?}" "${US_DOMAIN:?}" "${CERTBOT_EMAIL:?}"
export DEBIAN_FRONTEND=noninteractive
SRC=/tmp/deploy

step() { printf '\n==> %s\n' "$*"; }

wait_health() { # $1 = port, $2 = name
  for _ in $(seq 1 60); do
    code=$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$1/actuator/health" || true)
    if [ "$code" = "200" ]; then echo "   $2 is UP on :$1"; return 0; fi
    sleep 3
  done
  echo "   WARNING: $2 not healthy on :$1 after 3 min. Check: journalctl -u $3 -n 100 --no-pager"
  return 0
}

step "1/8 swap (2 GB, stops the JVMs getting OOM-killed)"
if ! swapon --show | grep -q /swapfile; then
  fallocate -l 2G /swapfile
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
  grep -q '/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

step "2/8 packages"
apt-get update -y
apt-get install -y openjdk-17-jre-headless nginx certbot python3-certbot-nginx \
                   postgresql redis-server openssl curl
systemctl enable --now postgresql redis-server nginx
java -version

step "3/8 Narayan Travels files"
id narayan >/dev/null 2>&1 || useradd --system --create-home --shell /usr/sbin/nologin narayan
install -d -o narayan -g narayan /opt/narayan-travels
install -o narayan -g narayan -m 644 "$SRC/narayan.jar"  /opt/narayan-travels/app.jar
install -o narayan -g narayan -m 755 "$SRC/run-prod.sh"  /opt/narayan-travels/run-prod.sh
install -o narayan -g narayan -m 600 "$SRC/narayan.env"  /opt/narayan-travels/.env

cat > /etc/systemd/system/narayan-travels.service <<'UNIT'
[Unit]
Description=Narayan Travels Spring Boot API
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=narayan
WorkingDirectory=/opt/narayan-travels
ExecStart=/opt/narayan-travels/run-prod.sh
Environment="JAVA_OPTS=-Xms128m -Xmx512m"
Environment="PORT=8080"
SuccessExitStatus=143
Restart=always
RestartSec=10

[Install]
WantedBy=multi-user.target
UNIT

step "4/8 URL Shortener files + local Postgres DB"
id urlshortener >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin urlshortener
install -d /opt/urlshortener /etc/urlshortener
install -o urlshortener -g urlshortener -m 644 "$SRC/urlshortener.jar" /opt/urlshortener/urlshortener.jar

US_ENV=/etc/urlshortener/urlshortener.env
if [ ! -f "$US_ENV" ]; then
  DB_PASS="$(openssl rand -hex 16)"
  JWT_SECRET="$(openssl rand -base64 48 | tr -d '\n')"
  sudo -u postgres psql -v ON_ERROR_STOP=1 <<SQL
DO \$\$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname='urlshortener') THEN
    CREATE ROLE urlshortener LOGIN PASSWORD '${DB_PASS}';
  ELSE
    ALTER ROLE urlshortener PASSWORD '${DB_PASS}';
  END IF;
END \$\$;
SQL
  sudo -u postgres psql -tAc "SELECT 1 FROM pg_database WHERE datname='urlshortener'" | grep -q 1 \
    || sudo -u postgres createdb -O urlshortener urlshortener
  cat > "$US_ENV" <<ENV
SPRING_PROFILES_ACTIVE=prod
SERVER_PORT=8081
APP_BASE_URL=https://${US_DOMAIN}
DB_USERNAME=urlshortener
DB_PASSWORD=${DB_PASS}
JWT_SECRET=${JWT_SECRET}
REDIS_HOST=localhost
REDIS_PORT=6379
ENV
  echo "   generated new DB password + JWT secret in $US_ENV"
else
  echo "   keeping existing $US_ENV"
fi
chown urlshortener:urlshortener "$US_ENV"
chmod 600 "$US_ENV"

# prod profile uses ddl-auto=validate, which won't create tables. Bootstrap once.
if ! sudo -u postgres psql -d urlshortener -tAc "select to_regclass('public.urls')" | grep -q urls; then
  echo "   creating schema (one-time ddl-auto=update run on :8091)..."
  # shellcheck disable=SC2046
  runuser -u urlshortener -- env $(grep -v '^#' "$US_ENV" | xargs) \
    java -Xmx384m -jar /opt/urlshortener/urlshortener.jar \
    --spring.jpa.hibernate.ddl-auto=update --server.port=8091 > /tmp/us-bootstrap.log 2>&1 &
  BOOT_PID=$!
  for _ in $(seq 1 90); do
    if sudo -u postgres psql -d urlshortener -tAc "select to_regclass('public.urls')" | grep -q urls; then
      echo "   schema created."; break
    fi
    if ! kill -0 "$BOOT_PID" 2>/dev/null; then
      echo "   bootstrap died:"; tail -n 30 /tmp/us-bootstrap.log; exit 1
    fi
    sleep 2
  done
  kill "$BOOT_PID" 2>/dev/null || true
  wait "$BOOT_PID" 2>/dev/null || true
fi

cat > /etc/systemd/system/urlshortener.service <<'UNIT'
[Unit]
Description=URL Shortener (Spring Boot)
After=network.target postgresql.service redis-server.service
Wants=postgresql.service redis-server.service

[Service]
Type=simple
User=urlshortener
Group=urlshortener
EnvironmentFile=/etc/urlshortener/urlshortener.env
ExecStart=/usr/bin/java -Xms128m -Xmx384m -jar /opt/urlshortener/urlshortener.jar
SuccessExitStatus=143
Restart=on-failure
RestartSec=5
NoNewPrivileges=true
ProtectSystem=full
ProtectHome=true
PrivateTmp=true

[Install]
WantedBy=multi-user.target
UNIT

step "5/8 start both apps"
systemctl daemon-reload
systemctl enable narayan-travels urlshortener
systemctl restart narayan-travels urlshortener
wait_health 8080 "Narayan Travels" narayan-travels
wait_health 8081 "URL Shortener"   urlshortener

step "6/8 nginx (plain HTTP first; certbot adds HTTPS next)"
rm -f /etc/nginx/sites-enabled/default

write_site() { # $1 file, $2 server_names, $3 port
  if grep -q ssl_certificate "$1" 2>/dev/null; then
    echo "   $1 already has HTTPS, keeping it"; return 0
  fi
  cat > "$1" <<NGINX
server {
    listen 80;
    listen [::]:80;
    server_name $2;
    client_max_body_size 10m;

    location / {
        proxy_pass http://127.0.0.1:$3;
        proxy_http_version 1.1;
        proxy_set_header Host              \$host;
        proxy_set_header X-Real-IP         \$remote_addr;
        # Overwrite (not append) so a client cannot spoof its IP for rate limits.
        proxy_set_header X-Forwarded-For   \$remote_addr;
        proxy_set_header X-Forwarded-Proto \$scheme;
        proxy_set_header X-Forwarded-Host  \$host;
        proxy_set_header X-Request-Id      \$request_id;
        proxy_read_timeout 60s;
    }
}
NGINX
}
write_site /etc/nginx/conf.d/narayan-travels.conf "$NT_DOMAINS" 8080
write_site /etc/nginx/conf.d/urlshortener.conf    "$US_DOMAIN"  8081
nginx -t
systemctl reload nginx

step "7/8 HTTPS (Let's Encrypt)"
nt_args=""
for d in $NT_DOMAINS; do nt_args="$nt_args -d $d"; done
# shellcheck disable=SC2086
certbot --nginx --non-interactive --agree-tos -m "$CERTBOT_EMAIL" --redirect --keep-until-expiring $nt_args \
  || echo "   WARNING: cert for Narayan domains failed — is DuckDNS pointing at this IP?"
certbot --nginx --non-interactive --agree-tos -m "$CERTBOT_EMAIL" --redirect --keep-until-expiring -d "$US_DOMAIN" \
  || echo "   WARNING: cert for $US_DOMAIN failed — is DuckDNS pointing at this IP?"
systemctl enable --now certbot.timer 2>/dev/null || true
nginx -t && systemctl reload nginx

step "8/8 public checks"
for d in $NT_DOMAINS $US_DOMAIN; do
  code=$(curl -s -o /dev/null -w '%{http_code}' "https://$d/actuator/health" || true)
  echo "   https://$d/actuator/health -> $code"
done
rm -rf "$SRC"
echo
echo "DONE."
