#!/usr/bin/env bash
# Redeploy Narayan Travels + URL Shortener onto ONE fresh Ubuntu 24.04 EC2 instance.
# Run this from your Mac, from any directory:
#
#   EC2_HOST=<elastic-ip> \
#   EC2_KEY_PATH=~/keys/new-box.pem \
#   CERTBOT_EMAIL=you@gmail.com \
#   ~/Downloads/travelapp/deploy/shared-box/redeploy.sh
#
# Before running:
#   1. Instance is up (t3.small, Ubuntu 24.04, ports 22/80/443 open) with an Elastic IP.
#   2. On duckdns.org, every domain below points at that Elastic IP.
#   3. Supabase project is RESUMED (it pauses after a week idle).
#
# Re-running is safe — use it for every later code update too.
set -euo pipefail

EC2_HOST="${EC2_HOST:?Set EC2_HOST to the Elastic IP}"
EC2_KEY_PATH="${EC2_KEY_PATH:?Set EC2_KEY_PATH to the new .pem}"
CERTBOT_EMAIL="${CERTBOT_EMAIL:?Set CERTBOT_EMAIL (Lets Encrypt expiry notices)}"
EC2_USER="${EC2_USER:-ubuntu}"

NT_DIR="${NT_DIR:-$HOME/Downloads/travelapp}"
US_DIR="${US_DIR:-$HOME/URL SHORTNER}"
# Both Narayan hostnames are served, so whichever one is on your CV works.
NT_DOMAINS="${NT_DOMAINS:-narayantravels.duckdns.org naryantravel.duckdns.org}"
US_DOMAIN="${US_DOMAIN:-linksimplifier.duckdns.org}"

SSH_OPTS=(-i "$EC2_KEY_PATH" -o StrictHostKeyChecking=accept-new)
REMOTE="$EC2_USER@$EC2_HOST"
HERE="$(cd "$(dirname "$0")" && pwd)"

echo "==> preflight"
chmod 400 "$EC2_KEY_PATH"
[ -f "$NT_DIR/.env" ] || { echo "Missing $NT_DIR/.env"; exit 1; }
if [ "${SKIP_DNS_CHECK:-0}" != "1" ]; then
  for d in $NT_DOMAINS $US_DOMAIN; do
    ip="$(dig +short "$d" | tail -n1)"
    if [ "$ip" != "$EC2_HOST" ]; then
      echo "   $d resolves to '${ip:-nothing}', not $EC2_HOST."
      echo "   Update it on duckdns.org, wait a minute, rerun. (SKIP_DNS_CHECK=1 to ignore.)"
      exit 1
    fi
    echo "   $d -> $ip OK"
  done
fi
ssh "${SSH_OPTS[@]}" "$REMOTE" true || { echo "Cannot SSH to $REMOTE"; exit 1; }

echo "==> build Narayan Travels"
( cd "$NT_DIR" && ./mvnw -q -DskipTests clean package )
NT_JAR="$(ls "$NT_DIR"/target/travelapp-*.jar | head -n1)"

echo "==> build URL Shortener"
if [ -x "$US_DIR/mvnw" ]; then MVN="./mvnw"; else MVN="mvn"; fi
( cd "$US_DIR" && $MVN -q -DskipTests clean package )
US_JAR="$(ls "$US_DIR"/target/urlshortener-*.jar | head -n1)"

echo "==> prepare Narayan prod env (your local .env is NOT modified)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
NT_PRIMARY="${NT_DOMAINS%% *}"
ORIGINS=""
for d in $NT_DOMAINS; do ORIGINS="${ORIGINS}https://$d,"; done
ORIGINS="${ORIGINS%,}"
grep -vE '^(APP_SITE_URL|APP_FRONTEND_ALLOWED_ORIGINS)=' "$NT_DIR/.env" > "$TMP/narayan.env"
printf '\nAPP_SITE_URL=https://%s\nAPP_FRONTEND_ALLOWED_ORIGINS=%s\n' "$NT_PRIMARY" "$ORIGINS" >> "$TMP/narayan.env"

echo "==> upload"
ssh "${SSH_OPTS[@]}" "$REMOTE" 'rm -rf /tmp/deploy && mkdir -p /tmp/deploy && chmod 700 /tmp/deploy'
scp "${SSH_OPTS[@]}" "$NT_JAR"                  "$REMOTE:/tmp/deploy/narayan.jar"
scp "${SSH_OPTS[@]}" "$NT_DIR/run-prod.sh"      "$REMOTE:/tmp/deploy/run-prod.sh"
scp "${SSH_OPTS[@]}" "$TMP/narayan.env"         "$REMOTE:/tmp/deploy/narayan.env"
scp "${SSH_OPTS[@]}" "$US_JAR"                  "$REMOTE:/tmp/deploy/urlshortener.jar"
scp "${SSH_OPTS[@]}" "$HERE/remote-provision.sh" "$REMOTE:/tmp/deploy/remote-provision.sh"

echo "==> provision (takes ~5 min on first run)"
ssh "${SSH_OPTS[@]}" "$REMOTE" \
  "sudo NT_DOMAINS='$NT_DOMAINS' US_DOMAIN='$US_DOMAIN' CERTBOT_EMAIL='$CERTBOT_EMAIL' bash /tmp/deploy/remote-provision.sh"

echo
echo "Live:"
for d in $NT_DOMAINS; do echo "  https://$d"; done
echo "  https://$US_DOMAIN/app/index.html"
