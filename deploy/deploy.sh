#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
domain=${1:-}
if [[ ! "$domain" =~ ^[a-zA-Z0-9][a-zA-Z0-9.-]*\.[a-zA-Z]{2,}$ ]]; then
  echo "Usage: bash deploy.sh api.example.com" >&2
  exit 2
fi
if [[ ! -s app.jar ]]; then
  echo "Extract the release archive first. app.jar is required." >&2
  exit 1
fi
docker compose version
chmod 644 app.jar Caddyfile
if [[ ! -e .env ]]; then
  tmp=$(mktemp .env.XXXXXX)
  trap 'rm -f -- "$tmp"' EXIT
  {
    echo "DOMAIN=$domain"
    for key in DB_PASSWORD REDIS_PASSWORD MQ_PASSWORD JWT_SECRET PAYMENT_WEBHOOK_SECRET; do
      value=$(openssl rand -hex 32)
      printf '%s=%s\n' "$key" "$value"
    done
    echo EVAL_ENABLED=false
  } > "$tmp"
  mv "$tmp" .env
elif ! grep -Fxq "DOMAIN=$domain" .env; then
  echo "The existing .env uses a different domain. Review it before restarting." >&2
  exit 1
fi
chmod 600 .env
docker compose config --quiet
docker compose up -d --wait --wait-timeout 420
curl -fsSL --retry 12 --retry-all-errors --retry-delay 5 --max-time 10 "https://$domain/actuator/health"
curl -fsSL --max-time 20 "https://$domain/docs" -o /dev/null
printf '\nSwagger https://%s/docs\n' "$domain"
