#!/usr/bin/env bash
set -euo pipefail

nacos="http://127.0.0.1:18848"
consumer="http://127.0.0.1:18092"
registry="$nacos/nacos/v1/ns/instance/list?serviceName=http-client-test-provider&groupName=DEFAULT_GROUP"

wait_for() {
  local url="$1"
  for _ in $(seq 1 90); do
    if curl -fsS "$url" >/dev/null 2>&1; then return 0; fi
    sleep 2
  done
  echo "Timed out waiting for $url" >&2
  return 1
}

wait_for "$nacos/nacos/v1/console/health/readiness"
wait_for "$consumer/actuator/health/readiness"

registered=false
for _ in $(seq 1 60); do
  count="$(curl -fsS "$registry" | jq '[.hosts[]? | select(.healthy == true and .enabled == true)] | length')"
  if [[ "$count" == "2" ]]; then registered=true; break; fi
  sleep 2
done
test "$registered" = true

instances="$(mktemp)"
trap 'rm -f "$instances"' EXIT
for index in $(seq 1 40); do
  correlation="http-client-it-$index"
  response="$(curl -fsS -H "X-Correlation-Id: $correlation" "$consumer/test/call")"
  jq -e --arg id "$correlation" '.service == "http-client-test-provider" and .correlationId == $id and (.instance | length > 0)' <<< "$response" >/dev/null
  jq -r '.instance' <<< "$response" >> "$instances"
done
distinct="$(sort -u "$instances" | wc -l | tr -d ' ')"
test "$distinct" -ge 2

echo "HTTP Client integration passed: Nacos service-name discovery, two-instance load balancing, and X-Correlation-Id propagation."
