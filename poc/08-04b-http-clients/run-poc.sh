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

registry_url='http://127.0.0.1:18848/nacos/v1/ns/instance/list?serviceName=poc-provider&groupName=DEFAULT_GROUP'
active_instances() {
  curl -fsS "$registry_url" | jq '[.hosts[]? | select(.healthy == true and .enabled == true)] | length'
}

wait_url "http://127.0.0.1:18848/nacos/v1/console/health/readiness"
wait_url "http://127.0.0.1:18081/actuator/health"
wait_url "http://127.0.0.1:18082/actuator/health"

for _ in $(seq 1 60); do
  if [[ "$(active_instances)" == "2" ]]; then break; fi
  sleep 2
done
test "$(active_instances)" = "2"
echo "| Nacos has two healthy and enabled Provider instances | PASS |" >> "$SUMMARY"

for spec in "HTTP_Service_Clients:18081" "OpenFeign:18082"; do
  name="${spec%%:*}"
  port="${spec##*:}"
  name="${name//_/ }"
  echo "[$name] starting service discovery and load-balancing checks"
  instance_file="$(mktemp)"
  for index in $(seq 1 30); do
    response="$(curl -fsS -H "X-Trace-Id: poc-${index}" "http://127.0.0.1:${port}/poc/probe")"
    jq -e '.service == "poc-provider" and (.traceId | startswith("poc-"))' <<< "$response" >/dev/null
    jq -r '.instance' <<< "$response" >> "$instance_file"
  done
  distinct="$(sort -u "$instance_file" | wc -l | tr -d ' ')"
  rm -f "$instance_file"
  echo "[$name] observed provider instances: $distinct"
  test "$distinct" -ge 2

  echo "[$name] checking JSON POST and trace propagation"
  post_response="$(curl -fsS -H 'Content-Type: application/json' -d '{"message":"hello","sequence":7}' "http://127.0.0.1:${port}/poc/echo")"
  jq -e '.body.message == "hello" and .body.sequence == 7' <<< "$post_response" >/dev/null

  echo "[$name] checking upstream HTTP error status mapping"
  fail_status="$(curl -sS -o /tmp/poc-fail.json -w '%{http_code}' "http://127.0.0.1:${port}/poc/fail")"
  missing_status="$(curl -sS -o /tmp/poc-missing.json -w '%{http_code}' "http://127.0.0.1:${port}/poc/missing")"
  echo "[$name] observed upstream statuses: fail=$fail_status missing=$missing_status"
  test "$fail_status" = "500"
  test "$missing_status" = "404"

  echo "[$name] checking configured 2-second read timeout"
  started="$(date +%s)"
  slow_curl_exit=0
  slow_status="$(curl -sS --max-time 8 -o /tmp/poc-slow.json -w '%{http_code}' "http://127.0.0.1:${port}/poc/slow?millis=5000")" || slow_curl_exit=$?
  elapsed="$(($(date +%s) - started))"
  echo "[$name] slow-call result: curl_exit=$slow_curl_exit http_status=${slow_status:-none} elapsed_seconds=$elapsed"
  test "$slow_curl_exit" = "0"
  test "$slow_status" = "504"
  test "$elapsed" -lt 5

  echo "| $name: service-name calls and two-instance load balancing | PASS |" >> "$SUMMARY"
  echo "| $name: JSON POST and Trace Header | PASS |" >> "$SUMMARY"
  echo "| $name: upstream HTTP 404/500 mapping | PASS |" >> "$SUMMARY"
  echo "| $name: 2-second read timeout mapped to HTTP 504 | PASS |" >> "$SUMMARY"
done

echo "[scale-down] reducing Provider from two instances to one"
docker compose -f compose.yaml up -d --scale provider=1 provider
scaled=false
for _ in $(seq 1 60); do
  if [[ "$(active_instances)" == "1" ]]; then
    scaled=true
    break
  fi
  sleep 2
done
test "$scaled" = true

wait_client_probe() {
  local name="$1"
  local url="$2"
  local response=""
  local status=""
  for _ in $(seq 1 30); do
    status="$(curl -sS -o /tmp/poc-scale-down.json -w '%{http_code}' "$url" || true)"
    if [[ "$status" == "200" ]]; then
      response="$(cat /tmp/poc-scale-down.json)"
      if jq -e '.service == "poc-provider"' <<< "$response" >/dev/null; then
        echo "[scale-down] $name recovered with provider $(jq -r '.instance' <<< "$response")"
        return 0
      fi
    fi
    sleep 2
  done
  echo "[scale-down] $name did not recover after Provider scale-down; last_status=${status:-none}" >&2
  return 1
}

wait_client_probe "HTTP Service Clients" "http://127.0.0.1:18081/poc/probe"
wait_client_probe "OpenFeign" "http://127.0.0.1:18082/poc/probe"
echo "| Both clients recover and continue after Provider scales down to one healthy and enabled instance | PASS |" >> "$SUMMARY"

cat "$SUMMARY"
