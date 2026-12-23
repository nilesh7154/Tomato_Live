#!/bin/sh
set -eu
# Use the direct Neon connection string. Keep credentials out of JDBC diagnostics.
case "${NEON_DATABASE_URL:-}" in
  postgresql://*:*@*.neon.tech/*) ;;
  *) echo "Set NEON_DATABASE_URL to the direct Neon PostgreSQL connection string" >&2; exit 1 ;;
esac
address=${NEON_DATABASE_URL#postgresql://}
credentials=${address%@*}
endpoint=${address##*@}
export SPRING_DATASOURCE_USERNAME="${credentials%%:*}"
export SPRING_DATASOURCE_PASSWORD="${credentials#*:}"
export SPRING_DATASOURCE_URL="jdbc:postgresql://${endpoint%%\?*}?sslmode=verify-full&sslrootcert=/etc/ssl/certs/ca-certificates.crt"
unset NEON_DATABASE_URL address credentials endpoint
case "${SPRING_RABBITMQ_ADDRESSES:-}" in
  amqps://*@*/*) ;;
  *) echo "Set the complete CloudAMQP amqps URL including virtual host" >&2; exit 1 ;;
esac
exec java -Xmx256m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -jar /app/app.jar
