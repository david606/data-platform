#!/bin/bash
# 验证 Kafka 重连退避配置是否真正绑定到客户端。
# 用法：./verify-kafka-backoff.sh
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.." || exit 1

load_env() {
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in ''|\#*) continue ;; esac
    key=${line%%=*}
    val=${line#*=}
    case "$key" in *[!A-Za-z0-9_]*) continue ;; esac
    export "$key=$val"
  done < "${ENV_FILE:-deploy/environments/.env.dev}"
}
load_env

export WORKER_OUTPUT_ROOT="$HOME/.data-platform/dev"
export PLATFORM_MANIFEST_ROOT="$HOME/.data-platform/dev"
export PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT="$HOME/.data-platform/dev"
mkdir -p "$WORKER_OUTPUT_ROOT"
LOG_DIR=/tmp/dp-dev
mkdir -p "$LOG_DIR"

echo "=== 启动 task-control 与 worker-runtime ==="
SERVER_PORT=8087 nohup java -jar services/task-control/target/task-control-service-1.0.0-SNAPSHOT.jar \
  > "$LOG_DIR/tc-backoff.log" 2>&1 &
TC_PID=$!
SERVER_PORT=8088 nohup java -jar services/worker-runtime/target/worker-runtime-service-1.0.0-SNAPSHOT.jar \
  > "$LOG_DIR/wr-backoff.log" 2>&1 &
WR_PID=$!

echo "waiting ..."
for i in $(seq 1 40); do
  tc=$(curl -s --noproxy '*' -o /dev/null -m 2 -w '%{http_code}' "http://127.0.0.1:8087/actuator/health")
  wr=$(curl -s --noproxy '*' -o /dev/null -m 2 -w '%{http_code}' "http://127.0.0.1:8088/actuator/health")
  if [ "$tc" = "200" ] && [ "$wr" = "200" ]; then
    echo "both healthy after ${i}x2s"
    break
  fi
  sleep 2
done

echo "=== health ==="
for p in 8087 8088; do
  printf '%s ' "$p"
  curl -s --noproxy '*' -m 3 "http://127.0.0.1:$p/actuator/health" -w " http=%{http_code}\n"
done

echo "=== Kafka 客户端实际生效的退避参数 ==="
for log in "$LOG_DIR/tc-backoff.log" "$LOG_DIR/wr-backoff.log"; do
  echo "--- $(basename "$log")"
  rg -o 'reconnect\.backoff\.ms = [0-9]+|reconnect\.backoff\.max\.ms = [0-9]+|retry\.backoff\.ms = [0-9]+' "$log" | sort -u | head -5
done

echo "=== 是否有 NoRouteToHost / 重连风暴 ==="
for log in "$LOG_DIR/tc-backoff.log" "$LOG_DIR/wr-backoff.log"; do
  n=$(rg -c 'NoRouteToHostException' "$log" 2>/dev/null || echo 0)
  r=$(rg -c 'Rebootstrapping' "$log" 2>/dev/null || echo 0)
  printf '%-16s NoRouteToHost=%s Rebootstrapping=%s\n' "$(basename "$log")" "$n" "$r"
done

echo "=== 停止 ==="
kill $TC_PID $WR_PID 2>/dev/null
wait $TC_PID $WR_PID 2>/dev/null
echo done
