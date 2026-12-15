#!/usr/bin/env bash
# Starts the backend in the background with the dev profile and waits until it answers its
# health endpoint. The process keeps running for the steps that follow.
#
# A backend that stops before it is healthy is reported at once, with its log, instead of after
# the whole timeout; one that answers with a status other than 2xx is reported with that response.
#
# Usage: start-backend.sh [log-file] [attempts]   (defaults: /tmp/cloudvault-backend.log, 150)
set -uo pipefail

log="${1:-/tmp/cloudvault-backend.log}"
attempts="${2:-150}"

nohup mvn -B -ntp -f backend/pom.xml spring-boot:run -Dspring-boot.run.profiles=dev \
  < /dev/null > "${log}" 2>&1 &
backend_pid=$!

for attempt in $(seq 1 "${attempts}"); do
  if curl -fsS http://localhost:8080/actuator/health > /dev/null 2>&1; then
    echo "The backend is healthy after ${attempt} attempts."
    exit 0
  fi
  if ! kill -0 "${backend_pid}" 2> /dev/null; then
    echo "The backend stopped before it became healthy."
    tail -n 200 "${log}"
    exit 1
  fi
  sleep 2
done

echo "The backend did not become healthy within $((attempts * 2)) seconds."
curl -sS http://localhost:8080/actuator/health || true
echo
tail -n 200 "${log}"
exit 1
