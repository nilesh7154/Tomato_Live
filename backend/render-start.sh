#!/bin/sh
set -eu
# Render supplies the credentials separately too. Keep them out of the JDBC URL.
case "${RENDER_POSTGRES_URL:-}" in
  postgresql://*@*/*) export SPRING_DATASOURCE_URL="jdbc:postgresql://${RENDER_POSTGRES_URL##*@}" ;;
  *) echo "Missing Render PostgreSQL connection string" >&2; exit 1 ;;
esac
unset RENDER_POSTGRES_URL
case "${SPRING_RABBITMQ_ADDRESSES:-}" in
  amqps://*@*/*) ;;
  *) echo "Set the complete CloudAMQP amqps URL including virtual host" >&2; exit 1 ;;
esac
exec java -Xmx256m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -jar /app/app.jar
