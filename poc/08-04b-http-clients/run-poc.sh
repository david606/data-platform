#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
mkdir -p results
SUMMARY="results/summary.md"
echo "# 08-04B POC execution result" > "$SUMMARY"
echo >> "$SUMMARY"
echo "| Check | Result |" >> "$SUMMARY"
echo "|---|---|" >> "$SUMMARY"

wait_url() {
  local url="$1"
  local attempts="${2:-90}"
  for _ in $(seq 1 "$attempts"); do
    if curl -fsS "$url" >/dev/null 2>&1; then return 0; fi
    sleep 2
  done
  echo "Timed out waiting for $url" >&2
  return 1
}

wait_url "http://127.0.0.1:18848/nacos/v1/console/health/readiness"
wait_url "http://127.0.0.1:18081/actuator/health"
wait_url "http://127.0.0.1:18082/actuator/health"

registry="$(curl -fsS 'http://127.0.0.1:18848/nacos/v1/ns/instance/list?serviceName=poc-provider&groupName=DEFAULT_GROUP')"
jq -e '(.hosts // []) | length == 2' <<< "$registry" >/dev/null
echo "| Nacos has two healthy Provider instances | PASS |" >> "$SUMMARY"

for spec in "HTTP Service Clients 18081" "OpenFeign 18082"; do
  read -r name port <<< "$spec"
  instance_file="$(mktemp)"
  for index in $(seq 1 30); do
    response="$(curl -fsS -H "X-Trace-Id: poc-${index}" "http://127.0.0.1:${port}/poc/probe")"
    jq -e '.service == "poc-provider" and (.traceId | startswith("poc-"))' <<< "$response" >/dev/null
    jq -r '.instance' <<< "$response" >> "$instance_file"
  done
  distinct="$(sort -u "$instance_file" | wc -l | tr -d ' ')"
  rm -f "$instance_file"
  test "$distinct" -ge 2

  post_response="$(curl -fsS -H 'Content-Type: application/json' -d '{"message":"hello","sequence":7}' "http://127.0.0.1:${port}/poc/echo")"
  jq -e '.body.message == "hello" and .body.sequence == 7' <<< "$post_response" >/dev/null

  fail_status="$(curl -sS -o /tmp/poc-fail.json -w '%{http_code}' "http://127.0.0.1:${port}/poc/fail")"
  missing_status="$(curl -sS -o /tmp/poc-missing.json -w '%{http_code}' "http://127.0.0.1:${port}/poc/missing")"
  test "$fail_status" = "500"
  test "$missing_status" = "404"

  started="$(date +%s)"
  slow_status="$(curl -sS --max-time 8 -o /tmp/poc-slow.json -w '%{http_code}' "http://127.0.0.1:${port}/poc/slow?millis=5000")"
  elapsed="$(($(date +%s) - started))"
  test "$slow_status" = "500"
  test "$elapsed" -lt 5

  echo "| $name: service-name calls and two-instance load balancing | PASS |" >> "$SUMMARY"
  echo "| $name: JSON POST and Trace Header | PASS |" >> "$SUMMARY"
  echo "| $name: upstream HTTP 404/500 mapping | PASS |" >> "$SUMMARY"
  echo "| $name: 2-second read timeout | PASS |" >> "$SUMMARY"
done

docker compose -f compose.yaml up -d --scale provider=1 provider
scaled=false
for _ in $(seq 1 60); do
  registry="$(curl -fsS 'http://127.0.0.1:18848/nacos/v1/ns/instance/list?serviceName=poc-provider&groupName=DEFAULT_GROUP')"
  if jq -e '(.hosts // []) | length == 1' <<< "$registry" >/dev/null; then
    scaled=true
    break
  fi
  sleep 2
done
test "$scaled" = true
curl -fsS http://127.0.0.1:18081/poc/probe >/dev/null
curl -fsS http://127.0.0.1:18082/poc/probe >/dev/null
echo "| Both clients continue after Provider scales down to one instance | PASS |" >> "$SUMMARY"

cat "$SUMMARY"
