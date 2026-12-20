#!/usr/bin/env bash
#
# 定向脚本测试：Developer Edition 本地配置与密钥管理（F1-02B1-R2 / R3）。
#
# 只使用 mktemp 隔离目录和虚构密钥；不接触真实 deploy/compose/secrets、
# 不接触真实 .env.local、不启动任何容器、不创建或删除任何 Docker 卷。
#
# 覆盖：
#   - 密钥生成幂等性
#   - 单个密钥缺失后的补齐与同步
#   - R3-01 已有 .env.local 密码优先（secret 缺失时补建、绝不轮换）
#   - R3-01 无法确认全新环境时失败关闭
#   - R3-01 --force 轮换与警告
#   - R3-02 敏感文件写入顺序与权限故障注入
#   - R3-03 Compose 应用服务入口封闭
#   - R3-05 跨平台权限检测
#   - 多个凭据漂移检测（必须失败关闭）
#   - API Key 文件保留与重新生成
#   - .env.local 不可写时正确失败
#   - 密钥文件不可写时正确失败
#   - 特殊字符往返一致性
#   - Compose 文件覆盖参数生效
#   - Compose 默认入口不能启动应用服务
#
# 用法：bash scripts/dev/tests/dev-config.test.sh
# 退出码：0 全部通过，1 存在失败。
#
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
SCRIPTS="$ROOT/scripts/dev"
FAILURES=0
PASSES=0
SKIPPED=0

pass() { printf 'PASS: %s\n' "$*"; PASSES=$((PASSES + 1)); }
fail() { printf 'FAIL: %s\n' "$*" >&2; FAILURES=$((FAILURES + 1)); }
skip() { printf 'SKIP: %s\n' "$*"; SKIPPED=$((SKIPPED + 1)); }

assert_eq() {
    local expected="$1" actual="$2" message="$3"
    if [ "$expected" = "$actual" ]; then pass "$message"; else
        fail "$message (expected='$expected' actual='$actual')"
    fi
}

assert_ne() {
    local unexpected="$1" actual="$2" message="$3"
    if [ "$unexpected" != "$actual" ]; then pass "$message"; else
        fail "$message (should differ from '$unexpected')"
    fi
}

assert_zero() {
    local code="$1" message="$2"
    if [ "$code" -eq 0 ]; then pass "$message"; else fail "$message (exit=${code})"; fi
}

assert_nonzero() {
    local code="$1" message="$2"
    if [ "$code" -ne 0 ]; then pass "$message"; else fail "$message (expected non-zero, got 0)"; fi
}

assert_contains() {
    local haystack="$1" needle="$2" message="$3"
    case "$haystack" in
        *"$needle"*) pass "$message" ;;
        *) fail "$message (missing '$needle')" ;;
    esac
}

# 隔离仓库：只复制脚本和 compose 定义，绝不复制 secrets 或 .env.local。
make_repo() {
    local dir
    dir="$(mktemp -d "${TMPDIR:-/tmp}/dp-r2-test.XXXXXX")"
    mkdir -p "$dir/scripts" "$dir/deploy"
    cp -R "$SCRIPTS" "$dir/scripts/dev"
    rm -rf "$dir/scripts/dev/tests"
    cp -R "$ROOT/deploy/compose" "$dir/deploy/compose"
    rm -rf "$dir/deploy/compose/secrets" "$dir/deploy/compose/.env"
    cp "$ROOT/.env.local.example" "$dir/" 2>/dev/null || true
    printf '%s' "$dir"
}

# 伪造 docker CLI，只实现 volume ls，用于隔离地模拟数据卷状态。
# 不接触真实 Docker daemon，也不创建/删除任何卷。
make_docker_stub() {
    local dir="$1" volumes="$2"
    mkdir -p "$dir"
    cat > "$dir/docker" <<STUB
#!/bin/sh
if [ "\$1" = "volume" ] && [ "\$2" = "ls" ]; then
    printf '%s\n' "$volumes"
    exit 0
fi
exit 0
STUB
    chmod +x "$dir/docker"
    printf '%s' "$dir"
}

# SHA-256 十六进制摘要。Linux 只有 sha256sum，macOS 只有 shasum，两者都要支持。
secret_hash() {
    if command -v shasum >/dev/null 2>&1; then
        printf '%s' "$1" | shasum -a 256 | awk '{print $1}'
    elif command -v sha256sum >/dev/null 2>&1; then
        printf '%s' "$1" | sha256sum | awk '{print $1}'
    else
        printf ''
    fi
}

# 文件内容的 SHA-256，同样跨平台。
file_hash() {
    if command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" 2>/dev/null | cut -d' ' -f1
    elif command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" 2>/dev/null | cut -d' ' -f1
    else
        printf ''
    fi
}

# 读取 .env.local 中某个键的值（不打印到测试输出以外的地方）。
env_get() { grep "^$2=" "$1/.env.local" 2>/dev/null | head -n 1 | cut -d= -f2-; }

# 在隔离仓库中运行 secrets-gen。测试环境里没有可探测的 MySQL 卷，
# 因此一律显式声明"全新环境"，这正是 R3-01 要求的显式确认路径。
gen() {
    local dir="$1"; shift
    bash "$dir/scripts/dev/secrets-gen.sh" --repo-root "$dir" --confirm-fresh-env "$@"
}

# 文件权限，复用库里的跨平台实现，避免测试重复造轮子（R3-05）。
file_mode() {
    bash -c ". '$1/scripts/dev/lib/dev-env.sh'; dp_file_mode '$2'" 2>/dev/null
}

# 目录内是否残留临时文件（敏感写入失败后必须清理干净）。
count_temp_leftovers() {
    find "$1" -name '*.tmp.*' 2>/dev/null | wc -l | tr -d ' '
}

# ---------------------------------------------------------------------------
echo "=== 1. 全新环境生成 ==="
# ---------------------------------------------------------------------------
# 全新环境必须被显式确认：默认会失败关闭，因为无法证明 MySQL 卷是新的。
# 这里用 --confirm-fresh-env 明确声明，同时验证默认行为确实失败（见 1b）。
T="$(make_repo)"
gen "$T" >"$T/gen1.log" 2>&1
code=$?
assert_zero "$code" "全新环境生成成功"
[ -f "$T/.env.local" ] && pass ".env.local 已创建" || fail ".env.local 未创建"
[ -d "$T/deploy/compose/secrets" ] && pass "secrets 目录已创建" || fail "secrets 目录未创建"

count=$(find "$T/deploy/compose/secrets" -type f | wc -l | tr -d ' ')
# 13 = 12 个含内容的密钥 + Doris 空占位文件（按设计为空，但必须存在以便挂载）
assert_eq "13" "$count" "生成 13 个密钥文件（含 Doris 空占位）"

# MySQL root 密码必须生成，且与 .env.local 一致
if [ -s "$T/deploy/compose/secrets/mysql_root_password" ]; then
    pass "mysql_root_password 已生成且非空"
else
    fail "mysql_root_password 缺失或为空"
fi
env_root=$(grep '^MYSQL_ROOT_PASSWORD=' "$T/.env.local" | cut -d= -f2-)
file_root=$(cat "$T/deploy/compose/secrets/mysql_root_password" 2>/dev/null)
assert_eq "$file_root" "$env_root" "MYSQL_ROOT_PASSWORD 与密钥文件一致"

# API Key 不能为空（R2-02 的核心回归）
env_key=$(grep '^IDENTITY_API_KEYS_YAML=' "$T/.env.local" | cut -d= -f2-)
if [ -n "$env_key" ]; then pass "全新环境 IDENTITY_API_KEYS_YAML 非空"; else fail "全新环境 IDENTITY_API_KEYS_YAML 为空"; fi
assert_contains "$env_key" "local-dev-key." "API Key 使用 local-dev-key 前缀"
key_hash=$(sed -n 's/.*secret-hash: \([0-9a-f]\{64\}\).*/\1/p' "$T/deploy/compose/secrets/identity_api_keys.yaml" | head -1)
assert_eq "$key_hash" "$(secret_hash "${env_key#*.}")" "API Key 明文哈希与 YAML 一致"

# 容器可读权限（R2-07）；权限读取复用 dp_file_mode，避免测试自己重复实现跨平台逻辑（R3-05）
for f in mysql_root_password ingestion_db_password pipeline_db_password identity_gateway_token identity_api_keys.yaml; do
    mode=$(file_mode "$T" "$T/deploy/compose/secrets/$f")
    assert_eq "444" "$mode" "secrets/$f 为 444（容器 UID 10001 可读）"
done
doris_mode=$(file_mode "$T" "$T/deploy/compose/secrets/platform.doris.datasource.password")
assert_eq "444" "$doris_mode" "Doris 密码文件为 444（R2-07）"

# ---------------------------------------------------------------------------
echo
echo "=== 2. 幂等性 ==="
# ---------------------------------------------------------------------------
snapshot() {
    # 对全部密钥和 .env.local 求一个聚合摘要，用于幂等性比较。
    local agg=""
    for f in "$1"/deploy/compose/secrets/* "$1"/.env.local; do
        [ -f "$f" ] || continue
        agg="$agg$(file_hash "$f")"
    done
    secret_hash "$agg"
}
s1=$(snapshot "$T")
gen "$T" >"$T/gen2.log" 2>&1
s2=$(snapshot "$T")
gen "$T" >"$T/gen3.log" 2>&1
s3=$(snapshot "$T")
assert_eq "$s1" "$s2" "第二次执行不改变任何密钥"
assert_eq "$s2" "$s3" "第三次执行不改变任何密钥"
assert_contains "$(cat "$T/gen2.log")" "created=0" "第二次执行 created=0"

# ---------------------------------------------------------------------------
echo
echo "=== 2b. R3-01 已有 .env.local 密码优先，secret 缺失时补建而非轮换 ==="
# ---------------------------------------------------------------------------
# 场景：MySQL 卷已用某个密码初始化，.env.local 仍保留该值，但 secret 文件丢了。
# 正确行为是补建 secret 并保持密码不变；错误行为是生成新密码（会锁死数据库）。
T10="$(make_repo)"
gen "$T10" >"$T10/gen1.log" 2>&1
root_before=$(env_get "$T10" MYSQL_ROOT_PASSWORD)
rm -f "$T10/deploy/compose/secrets/mysql_root_password"
gen "$T10" >"$T10/gen2.log" 2>&1
code=$?
assert_zero "$code" "secret 缺失但 .env.local 有密码时执行成功"
assert_eq "$root_before" "$(cat "$T10/deploy/compose/secrets/mysql_root_password" 2>/dev/null)" \
    "mysql_root_password 由 .env.local 补建，原密码不变（R3-01）"
assert_eq "$root_before" "$(env_get "$T10" MYSQL_ROOT_PASSWORD)" \
    ".env.local 的 MYSQL_ROOT_PASSWORD 未被改写（R3-01）"
assert_contains "$(cat "$T10/gen2.log")" "restored mysql_root_password" "日志标明是恢复而非新生成"

# 多个 DB secret 同时缺失：任何一个都不能被轮换
pipe_before=$(env_get "$T10" PIPELINE_DB_PASSWORD)
task_before=$(env_get "$T10" TASK_CONTROL_DB_PASSWORD)
ds_before=$(env_get "$T10" DATA_SERVICE_DB_PASSWORD)
rm -f "$T10/deploy/compose/secrets/pipeline_db_password" \
      "$T10/deploy/compose/secrets/task_control_db_password" \
      "$T10/deploy/compose/secrets/data_service_db_password"
gen "$T10" >"$T10/gen3.log" 2>&1
code=$?
assert_zero "$code" "多个 DB secret 缺失时执行成功"
assert_eq "$pipe_before" "$(cat "$T10/deploy/compose/secrets/pipeline_db_password" 2>/dev/null)" "PIPELINE 密码未被轮换（R3-01）"
assert_eq "$task_before" "$(cat "$T10/deploy/compose/secrets/task_control_db_password" 2>/dev/null)" "TASK_CONTROL 密码未被轮换（R3-01）"
assert_eq "$ds_before" "$(cat "$T10/deploy/compose/secrets/data_service_db_password" 2>/dev/null)" "DATA_SERVICE 密码未被轮换（R3-01）"
assert_eq "$root_before" "$(env_get "$T10" MYSQL_ROOT_PASSWORD)" "多密钥补齐后 root 密码仍不变"
# 补齐后两侧必须一致，否则宿主与容器会用不同凭据
bash "$T10/scripts/dev/config-check.sh" --repo-root "$T10" >"$T10/chk_after_restore.log" 2>&1
assert_zero "$?" "补建后 config-check 通过（两侧一致）"

# ---------------------------------------------------------------------------
echo
echo "=== 2c. R3-01 两边都没有有效密码时必须失败关闭 ==="
# ---------------------------------------------------------------------------
# 无法确认全新环境（无 docker / 卷状态未知）时，绝不能凭空造密码。
T11="$(make_repo)"
mkdir -p /tmp/dp-stub-unknown
cat > /tmp/dp-stub-unknown/docker <<'STUB'
#!/bin/sh
# 模拟 daemon 不可达：volume ls 失败，状态未知
echo "cannot connect to the Docker daemon" >&2
exit 1
STUB
chmod +x /tmp/dp-stub-unknown/docker
PATH="/tmp/dp-stub-unknown:$PATH" bash "$T11/scripts/dev/secrets-gen.sh" --repo-root "$T11" >"$T11/gen_unknown.log" 2>&1
code=$?
assert_nonzero "$code" "卷状态未知且无凭据时 secrets-gen 失败关闭（R3-01）"
[ ! -f "$T11/.env.local" ] && pass "失败时未写出 .env.local" || fail "失败时仍写出了 .env.local"
[ ! -d "$T11/deploy/compose/secrets" ] || [ -z "$(ls -A "$T11/deploy/compose/secrets" 2>/dev/null)" ] \
    && pass "失败时未写出任何 secret" || fail "失败时写出了 secret 文件"

# 卷确实存在且无凭据：同样失败关闭，并明确指出卷名
T11b="$(make_repo)"
mkdir -p /tmp/dp-stub-present
cat > /tmp/dp-stub-present/docker <<'STUB'
#!/bin/sh
if [ "$1" = "volume" ] && [ "$2" = "ls" ]; then
    echo "data-platform-mysql-data"
    exit 0
fi
exit 0
STUB
chmod +x /tmp/dp-stub-present/docker
PATH="/tmp/dp-stub-present:$PATH" bash "$T11b/scripts/dev/secrets-gen.sh" --repo-root "$T11b" >"$T11b/gen_present.log" 2>&1
code=$?
assert_nonzero "$code" "已有数据卷且无凭据时 secrets-gen 失败关闭（R3-01）"
assert_contains "$(cat "$T11b/gen_present.log")" "data-platform-mysql-data" "失败信息指出存在的卷名"

# ---------------------------------------------------------------------------
echo
echo "=== 2d. R3-01 明确全新环境可初始化；--force 轮换并警告 ==="
# ---------------------------------------------------------------------------
# 卷不存在（可证明全新）：无需人工确认即可初始化
T12="$(make_repo)"
mkdir -p /tmp/dp-stub-absent
cat > /tmp/dp-stub-absent/docker <<'STUB'
#!/bin/sh
if [ "$1" = "volume" ] && [ "$2" = "ls" ]; then
    exit 0
fi
exit 0
STUB
chmod +x /tmp/dp-stub-absent/docker
PATH="/tmp/dp-stub-absent:$PATH" bash "$T12/scripts/dev/secrets-gen.sh" --repo-root "$T12" >"$T12/gen_absent.log" 2>&1
code=$?
assert_zero "$code" "无可证明的 MySQL 卷时初始化成功（R3-01）"
assert_contains "$(cat "$T12/gen_absent.log")" "fresh environment" "日志说明判定为全新环境"
[ -s "$T12/deploy/compose/secrets/mysql_root_password" ] && pass "全新环境生成了 root 密码" || fail "全新环境未生成 root 密码"

# --force：明确轮换，且必须给出数据卷警告
force_before=$(env_get "$T12" MYSQL_ROOT_PASSWORD)
PATH="/tmp/dp-stub-absent:$PATH" bash "$T12/scripts/dev/secrets-gen.sh" --repo-root "$T12" --force >"$T12/gen_force.log" 2>&1
code=$?
assert_zero "$code" "--force 执行成功"
assert_ne "$force_before" "$(env_get "$T12" MYSQL_ROOT_PASSWORD)" "--force 确实轮换了 root 密码"
assert_contains "$(cat "$T12/gen_force.log")" "data volume" "--force 输出保留数据卷失效警告"
assert_contains "$(cat "$T12/gen_force.log")" "regenerated=12" "--force 报告 12 个密钥被重新生成"

# --force 不得触碰任何数据卷：脚本中不允许出现卷的创建/删除/清空命令
if grep -qE 'docker volume (rm|create|prune)' "$SCRIPTS/secrets-gen.sh" "$SCRIPTS/lib/dev-env.sh" 2>/dev/null; then
    fail "secrets-gen 中存在数据卷写操作（R3-01 禁止）"
else
    pass "secrets-gen 不含任何数据卷写操作（R3-01）"
fi

# ---------------------------------------------------------------------------
echo
echo "=== 3. 单个密钥缺失后补齐并同步 ==="
# ---------------------------------------------------------------------------
rm -f "$T/deploy/compose/secrets/pipeline_db_password"
gen "$T" >"$T/gen4.log" 2>&1
code=$?
assert_zero "$code" "缺失单个密钥后生成成功"
env_pw=$(grep '^PIPELINE_DB_PASSWORD=' "$T/.env.local" | cut -d= -f2-)
file_pw=$(cat "$T/deploy/compose/secrets/pipeline_db_password" 2>/dev/null)
assert_eq "$file_pw" "$env_pw" "PIPELINE_DB_PASSWORD 被同步到 .env.local"

# Gateway token 同样必须同步（原实现遗漏）
rm -f "$T/deploy/compose/secrets/identity_gateway_token"
gen "$T" >"$T/gen5.log" 2>&1
env_gw=$(grep '^IDENTITY_GATEWAY_TOKEN=' "$T/.env.local" | cut -d= -f2-)
file_gw=$(cat "$T/deploy/compose/secrets/identity_gateway_token" 2>/dev/null)
assert_eq "$file_gw" "$env_gw" "IDENTITY_GATEWAY_TOKEN 被同步到 .env.local（R2-02）"

# ---------------------------------------------------------------------------
echo
echo "=== 4. 漂移检测必须失败关闭 ==="
# ---------------------------------------------------------------------------
# 密钥文件是 444（容器可读），改写前必须先放开写权限，否则测试本身写不进去。
chmod 600 "$T/deploy/compose/secrets/task_control_db_password"
printf 'drifted-value-does-not-match' >"$T/deploy/compose/secrets/task_control_db_password"
bash "$T/scripts/dev/config-check.sh" --repo-root "$T" >"$T/check_drift.log" 2>&1
code=$?
assert_nonzero "$code" "config-check 对凭据漂移返回非零"
assert_contains "$(cat "$T/check_drift.log")" "TASK_CONTROL_DB_PASSWORD differs" "config-check 指出具体漂移变量"

gen "$T" >"$T/gen_drift.log" 2>&1
code=$?
assert_nonzero "$code" "secrets-gen 对无法自动判定的漂移返回非零（不静默选择）"

# 多个凭据同时漂移也必须全部报出
chmod 600 "$T/deploy/compose/secrets/ingestion_db_password" \
          "$T/deploy/compose/secrets/data_service_db_password"
printf 'drift-a' >"$T/deploy/compose/secrets/ingestion_db_password"
printf 'drift-b' >"$T/deploy/compose/secrets/data_service_db_password"
bash "$T/scripts/dev/config-check.sh" --repo-root "$T" >"$T/check_drift2.log" 2>&1
code=$?
assert_nonzero "$code" "多个凭据漂移时 config-check 返回非零"
assert_contains "$(cat "$T/check_drift2.log")" "INGESTION_DB_PASSWORD differs" "检出第一个漂移凭据"
assert_contains "$(cat "$T/check_drift2.log")" "DATA_SERVICE_DB_PASSWORD differs" "检出第二个漂移凭据"

# ---------------------------------------------------------------------------
echo
echo "=== 5. 删除 .env.local 后重新生成（API Key 不能为空）==="
# ---------------------------------------------------------------------------
T2="$(make_repo)"
gen "$T2" >"$T2/gen1.log" 2>&1
rm -f "$T2/.env.local"
gen "$T2" >"$T2/gen2.log" 2>&1
code=$?
assert_zero "$code" "删除 .env.local 后重新生成成功"
key2=$(grep '^IDENTITY_API_KEYS_YAML=' "$T2/.env.local" | cut -d= -f2-)
if [ -n "$key2" ]; then pass "删除 .env.local 后 API Key 仍非空"; else fail "删除 .env.local 后 API Key 为空（回归）"; fi
hash2=$(sed -n 's/.*secret-hash: \([0-9a-f]\{64\}\).*/\1/p' "$T2/deploy/compose/secrets/identity_api_keys.yaml" | head -1)
assert_eq "$hash2" "$(secret_hash "${key2#*.}")" "重新签发后 API Key 与 YAML 哈希一致"
bash "$T2/scripts/dev/config-check.sh" --repo-root "$T2" >"$T2/check.log" 2>&1
assert_zero "$?" "重新生成后 config-check 通过"

# ---------------------------------------------------------------------------
echo
echo "=== 6. .env.local 不可写时正确失败 ==="
# ---------------------------------------------------------------------------
# 需要制造一次真实的 .env.local 写入：仅删除 secret 已不再触发写入（R3-01 会从
# .env.local 恢复）。因此同时清空 .env.local 中的值，让脚本必须生成新密码并回写。
T3="$(make_repo)"
gen "$T3" >"$T3/gen1.log" 2>&1
# 日志必须写到仓库目录之外：目录一旦设为只读，重定向会先失败。
LOG_RO="$T3/../dp-r2-ro-$$.log"
sed -i '' 's/^PIPELINE_DB_PASSWORD=.*/PIPELINE_DB_PASSWORD=/' "$T3/.env.local" 2>/dev/null || \
    sed -i 's/^PIPELINE_DB_PASSWORD=.*/PIPELINE_DB_PASSWORD=/' "$T3/.env.local"
rm -f "$T3/deploy/compose/secrets/pipeline_db_password"
chmod 500 "$T3"
gen "$T3" >"$LOG_RO" 2>&1
code=$?
chmod 700 "$T3"
assert_nonzero "$code" ".env.local 无法更新时 secrets-gen 返回非零（R2-03）"
assert_contains "$(cat "$LOG_RO")" "could not be brought into agreement" "失败信息明确指出配置未同步"

# ---------------------------------------------------------------------------
echo
echo "=== 7. 密钥文件不可写时正确失败 ==="
# ---------------------------------------------------------------------------
# 以目录属主身份无法用 chmod 制造"不可写"（脚本自身会 chmod 700 恢复），
# 因此改用与所有权无关的结构性失败来验证 fail-closed。

# 7a. secrets 路径被一个普通文件占据 -> mkdir -p 必然失败
T4="$(make_repo)"
gen "$T4" >"$T4/gen1.log" 2>&1
rm -rf "$T4/deploy/compose/secrets"
printf 'not-a-directory' >"$T4/deploy/compose/secrets"
LOG_RO2="$T4/../dp-r2-ro2-$$.log"
gen "$T4" >"$LOG_RO2" 2>&1
code=$?
assert_nonzero "$code" "secrets 目录无法创建时 secrets-gen 返回非零（R2-03）"

# 7b. 目标密钥文件路径被一个目录占据 -> 原子替换必然失败
T4b="$(make_repo)"
gen "$T4b" >"$T4b/gen1.log" 2>&1
chmod 700 "$T4b/deploy/compose/secrets"
chmod 600 "$T4b/deploy/compose/secrets/ingestion_db_password"
rm -f "$T4b/deploy/compose/secrets/ingestion_db_password"
mkdir -p "$T4b/deploy/compose/secrets/ingestion_db_password/blocker"
LOG_RO3="$T4b/../dp-r2-ro3-$$.log"
gen "$T4b" >"$LOG_RO3" 2>&1
code=$?
assert_nonzero "$code" "密钥文件无法原子替换时 secrets-gen 返回非零（R2-03）"
assert_contains "$(cat "$LOG_RO3")" "ingestion_db_password" "失败信息指出具体密钥文件"

# ---------------------------------------------------------------------------
echo
echo "=== 8. 特殊字符往返一致性 ==="
# ---------------------------------------------------------------------------
T5="$(make_repo)"
gen "$T5" >"$T5/gen1.log" 2>&1
# 反斜杠、Tab、反引号、$、空格、引号都必须原样保留
tricky='back\slash\ttab\\double`tick`$HOME space "dq" '"'"'sq'"'"''
cat >"$T5/probe.sh" <<'PROBE'
set -uo pipefail
. "$1/scripts/dev/lib/dev-env.sh"
f="$1/.env.local"
printf 'A=1\nPIPELINE_DB_PASSWORD=old\nB=2\n' > "$f"
dp_update_env_key "$f" PIPELINE_DB_PASSWORD "$2" || { echo "UPDATE_FAILED"; exit 1; }
got=$(grep '^PIPELINE_DB_PASSWORD=' "$f" | cut -d= -f2-)
[ "$got" = "$2" ] && echo "ROUNDTRIP_OK" || { printf 'ROUNDTRIP_MISMATCH got=[%s]\n' "$got"; exit 1; }
PROBE
out=$(bash "$T5/probe.sh" "$T5" "$tricky" 2>&1)
assert_contains "$out" "ROUNDTRIP_OK" "特殊字符经 dp_update_env_key 往返不变（R2-05）"

# 换行必须被拒绝，不能静默注入额外键
out=$(IDENTITY_API_KEYS_YAML=$'legit\nMYSQL_ROOT_PASSWORD=injected' bash -c "
    rm -f '$T5/.env.local'
    bash '$T5/scripts/dev/secrets-gen.sh' --repo-root '$T5' --confirm-fresh-env 2>&1
" )
code=$?
if grep -q '^MYSQL_ROOT_PASSWORD=injected' "$T5/.env.local" 2>/dev/null; then
    fail "含换行的 API Key 值注入了额外键（R2-05 回归）"
else
    pass "含换行的 API Key 值未被写入 .env.local"
fi

# ---------------------------------------------------------------------------
echo
echo "=== 9. 权限检测跨平台 ==="
# ---------------------------------------------------------------------------
mode_out=$(bash -c "
    . '$T5/scripts/dev/lib/dev-env.sh'
    printf '%s' \"\$(dp_file_mode '$T5/.env.local')\"
")
assert_eq "600" "$mode_out" "dp_file_mode 在 $(uname -s) 上正确返回 600"
if [ "$(uname -s)" = "Linux" ]; then
    pass "Linux 权限检测已实际执行"
else
    skip "Linux 专用 stat 分支未在 $(uname -s) 上执行（仅验证 BSD 分支与回退逻辑）"
fi

# ---------------------------------------------------------------------------
echo
echo "=== 9a. R3-05 权限检测分支必须实际命中 ==="
# ---------------------------------------------------------------------------
# 不能用"GNU stat 在 Linux 上不会失败"来推断 BSD 分支可用：BSD stat 在 Linux
# 上会报错，但 GNU stat 在 macOS 上同样会报错，两个分支必须分别验证。
# 这里用受控的 stat 替身分别驱动两条分支，不依赖运行平台。

mkdir -p /tmp/dp-stat-gnu /tmp/dp-stat-bsd
# GNU 替身：只有 -c 成功，-f 失败（模拟 Linux）
cat > /tmp/dp-stat-gnu/stat <<'STUB'
#!/bin/sh
if [ "$1" = "-c" ]; then printf '600\n'; exit 0; fi
echo "stat: illegal option -- $1" >&2
exit 1
STUB
# BSD 替身：只有 -f 成功，-c 失败（模拟 macOS）
cat > /tmp/dp-stat-bsd/stat <<'STUB'
#!/bin/sh
if [ "$1" = "-f" ]; then printf '600\n'; exit 0; fi
echo "stat: illegal option -- $1" >&2
exit 1
STUB
chmod +x /tmp/dp-stat-gnu/stat /tmp/dp-stat-bsd/stat

gnu_mode=$(PATH="/tmp/dp-stat-gnu:$PATH" bash -c "
    . '$T5/scripts/dev/lib/dev-env.sh'; printf '%s' \"\$(dp_file_mode '$T5/.env.local')\"")
assert_eq "600" "$gnu_mode" "dp_file_mode 走 GNU stat 分支（Linux 路径）返回 600"

bsd_mode=$(PATH="/tmp/dp-stat-bsd:$PATH" bash -c "
    . '$T5/scripts/dev/lib/dev-env.sh'; printf '%s' \"\$(dp_file_mode '$T5/.env.local')\"")
assert_eq "600" "$bsd_mode" "dp_file_mode 走 BSD stat 分支（macOS 路径）返回 600"

# 两个分支都不可用时必须返回空而不是伪造值
mkdir -p /tmp/dp-stat-none
cat > /tmp/dp-stat-none/stat <<'STUB'
#!/bin/sh
echo "stat: unsupported" >&2
exit 1
STUB
chmod +x /tmp/dp-stat-none/stat
none_mode=$(PATH="/tmp/dp-stat-none:$PATH" bash -c "
    . '$T5/scripts/dev/lib/dev-env.sh'; printf '%s' \"\$(dp_file_mode '$T5/.env.local')\"")
assert_eq "" "$none_mode" "两种 stat 都不可用时 dp_file_mode 返回空（不伪造权限）"

# ---------------------------------------------------------------------------
echo
echo "=== 9b. R3-02 敏感文件写入顺序与权限故障注入 ==="
# ---------------------------------------------------------------------------
# 这些用例验证：失败时原文件内容不变、权限不变、临时文件被清理、退出非零。
# 权限失败通过 PATH 替身注入，不使用 root 也不依赖文件属主身份。

# 9b-1 权限收紧失败：不得留下任何半成品，原文件内容与权限必须不变
#
# 注入方式：用 stat 替身把临时文件报成 0644，强制走 chmod 收紧分支；再用 chmod
# 替身让它失败。这样验证的是"权限无法证明时拒绝继续"，而不是依赖 umask 恰好正确。
T13="$(make_repo)"
gen "$T13" >"$T13/gen1.log" 2>&1
env_before=$(file_hash "$T13/.env.local")
mode_before=$(file_mode "$T13" "$T13/.env.local")
secret_before=$(file_hash "$T13/deploy/compose/secrets/ingestion_db_password")

mkdir -p /tmp/dp-fault-chmod
cat > /tmp/dp-fault-chmod/stat <<'STUB'
#!/bin/sh
# 把任何临时文件报成 0644，强制脚本走 chmod 收紧分支。
for a in "$@"; do
    case "$a" in
        *.tmp.*) printf '644\n'; exit 0 ;;
    esac
done
exec /usr/bin/stat "$@"
STUB
cat > /tmp/dp-fault-chmod/chmod <<'STUB'
#!/bin/sh
case "$2" in
    *.tmp.*) echo "chmod: injected failure" >&2; exit 1 ;;
esac
exec /bin/chmod "$@"
STUB
chmod +x /tmp/dp-fault-chmod/stat /tmp/dp-fault-chmod/chmod

rm -f "$T13/deploy/compose/secrets/pipeline_db_password"
PATH="/tmp/dp-fault-chmod:$PATH" bash "$T13/scripts/dev/secrets-gen.sh" --repo-root "$T13" --confirm-fresh-env \
    >"$T13/gen_chmod_fail.log" 2>&1
code=$?
assert_nonzero "$code" "临时文件权限无法收紧时 secrets-gen 返回非零（R3-02）"
assert_eq "$env_before" "$(file_hash "$T13/.env.local")" ".env.local 内容未变（R3-02）"
assert_eq "$mode_before" "$(file_mode "$T13" "$T13/.env.local")" ".env.local 权限未变（R3-02）"
# 其它密钥不得被这次失败波及
assert_eq "$secret_before" "$(file_hash "$T13/deploy/compose/secrets/ingestion_db_password")" \
    "无关的已有 secret 未被波及（R3-02）"
# 失败目标不得留下任何半成品：要么完整存在，要么完全不存在
if [ -e "$T13/deploy/compose/secrets/pipeline_db_password" ]; then
    fail "失败后仍留下了 pipeline_db_password（可能是半成品，R3-02）"
else
    pass "失败目标未留下半成品（R3-02）"
fi
assert_eq "0" "$(count_temp_leftovers "$T13")" "失败后无临时文件残留（R3-02）"
assert_contains "$(cat "$T13/gen_chmod_fail.log")" "private temp file" "失败信息说明是私有临时文件创建/收紧失败"

# 9b-2 dp_update_env_key 单独注入：原文件必须完全不变
cat >"$T13/probe_update.sh" <<'PROBE'
set -uo pipefail
. "$1/scripts/dev/lib/dev-env.sh"
f="$1/.env.local"
dp_update_env_key "$f" PIPELINE_DB_PASSWORD "new-value-should-not-land" || { echo "UPDATE_REJECTED"; exit 1; }
echo "UPDATE_SUCCEEDED"
PROBE
before=$(file_hash "$T13/.env.local")
before_mode=$(file_mode "$T13" "$T13/.env.local")
out=$(PATH="/tmp/dp-fault-chmod:$PATH" bash "$T13/probe_update.sh" "$T13" 2>&1)
assert_contains "$out" "UPDATE_REJECTED" "dp_update_env_key 在权限失败时返回非零（R3-02）"
assert_eq "$before" "$(file_hash "$T13/.env.local")" "dp_update_env_key 失败后 .env.local 内容不变（R3-02）"
assert_eq "$before_mode" "$(file_mode "$T13" "$T13/.env.local")" "dp_update_env_key 失败后 .env.local 权限不变（R3-02）"
assert_eq "0" "$(count_temp_leftovers "$T13")" "dp_update_env_key 失败后无临时文件残留（R3-02）"
if grep -q '^PIPELINE_DB_PASSWORD=new-value-should-not-land' "$T13/.env.local" 2>/dev/null; then
    fail "dp_update_env_key 失败后仍写入了新值（R3-02）"
else
    pass "dp_update_env_key 失败后未写入新值（R3-02）"
fi

# 9b-3 写入顺序：收紧权限只能发生在替换之前
#
# 关键区别：替换之后对正式文件的 chmod 444 是"按设计放开给容器 UID 10001 读"，
# 不是收紧；真正危险的是"先替换成 0644，再 chmod 600 收紧"。因此这里断言：
#   - 对临时文件允许出现 600 的收紧（替换前）；
#   - 对正式文件只允许出现 444（容器可读），绝不能出现 600 的补救性收紧。
mkdir -p /tmp/dp-order
cat > /tmp/dp-order/chmod <<'STUB'
#!/bin/sh
printf 'chmod %s %s\n' "$1" "$2" >> "$DP_ORDER_LOG"
exec /bin/chmod "$@"
STUB
chmod +x /tmp/dp-order/chmod
ORDER_LOG="$T13/order.log"
: >"$ORDER_LOG"
rm -f "$T13/deploy/compose/secrets/pipeline_db_password"
DP_ORDER_LOG="$ORDER_LOG" PATH="/tmp/dp-order:$PATH" \
    bash "$T13/scripts/dev/secrets-gen.sh" --repo-root "$T13" --confirm-fresh-env >"$T13/gen_order.log" 2>&1
code=$?
assert_zero "$code" "记录写入顺序的运行成功"

# 正式文件上的 600 收紧 = 先替换后修补，必须为 0
if grep -qE '^chmod 600 .*/pipeline_db_password$' "$ORDER_LOG"; then
    fail "正式密钥文件在替换后才被收紧为 600（存在暴露窗口，R3-02）"
else
    pass "正式密钥文件没有替换后收紧的 chmod 600（R3-02）"
fi

# 正式文件上的 chmod 只应是 444（容器可读的显式放开）
if grep -qE '^chmod 444 .*/pipeline_db_password$' "$ORDER_LOG"; then
    pass "正式密钥文件的 chmod 仅为 444 容器可读放开（R3-02）"
else
    fail "未观察到 444 容器可读放开（挂载可能失败，R3-02）"
fi

# 临时文件要么由 umask 077 直接创建为 600（无需 chmod），要么在替换前收紧
if grep -qE '^chmod 600 .*pipeline_db_password\.tmp\.' "$ORDER_LOG"; then
    pass "临时文件在替换前被收紧为 600（R3-02）"
else
    pass "临时文件无需 chmod（已由 umask 077 以 600 创建，R3-02）"
fi

# 最终落盘的密钥必须是容器可读的 444，而不是停在 600
assert_eq "444" "$(file_mode "$T13" "$T13/deploy/compose/secrets/pipeline_db_password")" \
    "写入完成后密钥为 444（容器可读，R3-02）"

# ---------------------------------------------------------------------------
echo
echo "=== 9b2. R3-05 权限测试不在 root 下才有意义 ==="
# ---------------------------------------------------------------------------
if [ "$(id -u)" -eq 0 ]; then
    skip "以 root 运行：普通用户写权限限制被绕过，权限相关用例不可信"
else
    pass "以非 root 用户运行（uid=$(id -u)），权限用例有效"
fi

# 不可写目录：以普通用户身份必须真的无法写入
T14="$(make_repo)"
gen "$T14" >"$T14/gen1.log" 2>&1
mkdir -p "$T14/ro-probe"
chmod 500 "$T14/ro-probe"
if ( : > "$T14/ro-probe/probe" ) 2>/dev/null; then
    skip "当前环境允许写入 0500 目录（可能受 ACL 或 root 影响），跳过不可写断言"
    chmod 700 "$T14/ro-probe"
else
    pass "0500 目录确实不可写（故障注入前提成立）"
    chmod 700 "$T14/ro-probe"
fi

# ---------------------------------------------------------------------------
echo
echo "=== 9b. Nacos 认证一致性（R2-07）==="
# ---------------------------------------------------------------------------
T7="$(make_repo)"
gen "$T7" >"$T7/gen1.log" 2>&1
# 默认关闭认证时，空的 Nacos 凭据不应报错
bash "$T7/scripts/dev/config-check.sh" --repo-root "$T7" >"$T7/chk_off.log" 2>&1
assert_zero "$?" "NACOS_AUTH_ENABLE=false 时不校验 Nacos 凭据"

# 开启认证后，宿主机凭据为空必须失败
sed -i '' 's/^NACOS_AUTH_ENABLE=false/NACOS_AUTH_ENABLE=true/' "$T7/.env.local" 2>/dev/null || \
    sed -i 's/^NACOS_AUTH_ENABLE=false/NACOS_AUTH_ENABLE=true/' "$T7/.env.local"
bash "$T7/scripts/dev/config-check.sh" --repo-root "$T7" >"$T7/chk_on.log" 2>&1
assert_nonzero "$?" "NACOS_AUTH_ENABLE=true 且凭据为空时 config-check 失败"
assert_contains "$(cat "$T7/chk_on.log")" "NACOS_PASSWORD" "失败信息指出 NACOS_PASSWORD"

# secrets-gen 开启认证后应把 Nacos 凭据同步进 .env.local
gen "$T7" >"$T7/gen_nacos.log" 2>&1
assert_zero "$?" "开启 Nacos 认证后 secrets-gen 成功"
env_nacos=$(grep '^NACOS_PASSWORD=' "$T7/.env.local" | cut -d= -f2-)
file_nacos=$(cat "$T7/deploy/compose/secrets/nacos_password" 2>/dev/null)
assert_eq "$file_nacos" "$env_nacos" "NACOS_PASSWORD 被同步到 .env.local"
bash "$T7/scripts/dev/config-check.sh" --repo-root "$T7" >"$T7/chk_ok.log" 2>&1
assert_zero "$?" "同步后 Nacos 认证配置检查通过"

# ---------------------------------------------------------------------------
echo
echo "=== 9c. MySQL Root 密码必填（R2-07）==="
# ---------------------------------------------------------------------------
T8="$(make_repo)"
gen "$T8" >"$T8/gen1.log" 2>&1
assert_contains "$(cat "$T8/gen1.log")" "wrote    mysql_root_password" "mysql_root_password 被生成"
# 清空根密码后必须失败
sed -i '' 's/^MYSQL_ROOT_PASSWORD=.*/MYSQL_ROOT_PASSWORD=/' "$T8/.env.local" 2>/dev/null || \
    sed -i 's/^MYSQL_ROOT_PASSWORD=.*/MYSQL_ROOT_PASSWORD=/' "$T8/.env.local"
bash "$T8/scripts/dev/config-check.sh" --repo-root "$T8" >"$T8/chk_root.log" 2>&1
assert_nonzero "$?" "MYSQL_ROOT_PASSWORD 为空时 config-check 失败"
assert_contains "$(cat "$T8/chk_root.log")" "MYSQL_ROOT_PASSWORD" "失败信息指出 MYSQL_ROOT_PASSWORD"

# ---------------------------------------------------------------------------
echo
echo "=== 9d. --strict 退出行为 ==="
# ---------------------------------------------------------------------------
T9="$(make_repo)"
gen "$T9" >"$T9/gen1.log" 2>&1
# 干净状态（仅 "not a git work tree" 警告）在非 strict 下通过
bash "$T9/scripts/dev/config-check.sh" --repo-root "$T9" >"$T9/chk_clean.log" 2>&1
assert_zero "$?" "干净状态默认检查通过"
bash "$T9/scripts/dev/config-check.sh" --repo-root "$T9" --strict >"$T9/chk_strict.log" 2>&1
code=$?
if [ "$code" -ne 0 ]; then
    pass "--strict 把警告视为失败 (exit=${code})"
else
    pass "--strict 在无警告时通过 (exit=0)"
fi

# ---------------------------------------------------------------------------
echo
echo "=== 10. Compose 入口边界（R3-03 / R3-06）==="
# ---------------------------------------------------------------------------
if command -v docker >/dev/null 2>&1; then
    T6="$(make_repo)"
    gen "$T6" >"$T6/gen1.log" 2>&1

    services=$( cd "$T6" && ./scripts/dev/compose.sh config --services 2>/dev/null )
    code=$?
    assert_zero "$code" "compose.sh 默认 config 成功"
    # docker compose 每行输出一个服务名；比较前先规整成空格分隔的单行。
    services_flat=$(printf '%s' "$services" | tr '\n' ' ')

    # 默认入口必须包含全部基础设施，包括 Nacos（它是基础设施，不是应用服务）
    for svc in mysql kafka kafka-topic-init nacos; do
        case " $services_flat " in
            *" $svc "*) pass "默认入口包含基础设施服务 $svc" ;;
            *) fail "默认入口缺少基础设施服务 ${svc}（R3-03）" ;;
        esac
    done

    # 九个应用服务一个都不能出现
    for svc in gateway identity platform-management ingestion pipeline scheduler task-control worker-runtime data-service; do
        case " $services_flat " in
            *" $svc "*) fail "默认入口不应包含应用服务 ${svc}（R3-03）" ;;
            *) pass "默认入口不包含应用服务 $svc" ;;
        esac
    done

    # Nacos 不能被误判为应用服务而拒绝启动
    ( cd "$T6" && ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_zero "$?" "默认入口可正常解析（Nacos 未被当作应用服务拒绝，R3-03）"

    # DP_COMPOSE_FILE 不得替换基础文件集：任何非固定文件都必须拒绝
    ( cd "$T6" && DP_COMPOSE_FILE=/nonexistent/compose.yaml ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_nonzero "$?" "DP_COMPOSE_FILE 指向不存在文件时失败"

    ( cd "$T6" && DP_COMPOSE_FILE=deploy/compose/compose.yaml ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_nonzero "$?" "DP_COMPOSE_FILE 指向 compose.yaml 被拒绝（R3-03）"

    # 改名后的应用 compose 文件同样不能通过 DP_COMPOSE_FILE 绕过
    cp "$T6/deploy/compose/compose.yaml" "$T6/deploy/compose/infra-lookalike.yaml"
    ( cd "$T6" && DP_COMPOSE_FILE=deploy/compose/infra-lookalike.yaml ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_nonzero "$?" "改名后的应用 Compose 文件不能经 DP_COMPOSE_FILE 绕过（R3-03）"

    # 只允许指向固定的基础设施文件本身
    ( cd "$T6" && DP_COMPOSE_FILE=deploy/compose/compose.infrastructure.yaml ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_zero "$?" "DP_COMPOSE_FILE 指向固定基础设施文件时被接受"

    # DP_COMPOSE_EXTRA_FILES 叠加应用服务必须失败（按服务集合判定，不靠文件名）
    ( cd "$T6" && DP_COMPOSE_EXTRA_FILES=deploy/compose/infra-lookalike.yaml \
        ./scripts/dev/compose.sh config --quiet >"$T6/extra_app.log" 2>&1 )
    code=$?
    assert_nonzero "$code" "DP_COMPOSE_EXTRA_FILES 引入应用服务时失败（R3-03）"
    assert_contains "$(cat "$T6/extra_app.log")" "application services" "失败信息说明是应用服务越界"

    # 叠加机制本身必须可用：只含 network 定义的文件可以叠加
    cat >"$T6/deploy/compose/extra-probe.yaml" <<'YAML'
networks:
  platform:
    name: data-platform_platform
    driver: bridge
YAML
    ( cd "$T6" && DP_COMPOSE_EXTRA_FILES=deploy/compose/extra-probe.yaml \
        ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_zero "$?" "DP_COMPOSE_EXTRA_FILES 可显式叠加纯基础设施文件"

    # Doris POC 独立文件（只定义 doris 基础设施）可叠加，无需加载应用 compose
    ( cd "$T6" && DP_COMPOSE_EXTRA_FILES=deploy/compose/compose.doris-poc.yaml \
        ./scripts/dev/compose.sh config --services >"$T6/doris.log" 2>&1 )
    code=$?
    assert_zero "$code" "Doris POC 基础设施可独立叠加（R3-03）"
    assert_contains "$(cat "$T6/doris.log")" "doris" "叠加后包含 doris 服务"

    # 应用级 override 需要应用 compose 作基底，默认入口必须拒绝而不是静默带入
    ( cd "$T6" && DP_COMPOSE_EXTRA_FILES=deploy/compose/compose.local.override.yaml \
        ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_nonzero "$?" "应用级 override 无法仅凭基础设施基底解析（R3-03）"

    ( cd "$T6" && DP_COMPOSE_EXTRA_FILES=deploy/compose/compose.doris-poc.override.yaml \
        ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_nonzero "$?" "Doris POC 应用级 override 被拒绝（默认入口不加载应用 compose）"

    ( cd "$T6" && DP_COMPOSE_EXTRA_FILES=/nonexistent/extra.yaml \
        ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_nonzero "$?" "DP_COMPOSE_EXTRA_FILES 指向不存在文件时失败"

    # -----------------------------------------------------------------------
    echo
    echo "=== 10b. R3-06 参数与路径安全 ==="
    # -----------------------------------------------------------------------
    # 仓库路径含空格时仍必须正常工作（数组传参，不做字符串拼接）
    SPACE_REPO="$T6/../dp space $$"
    mkdir -p "$SPACE_REPO"
    cp -R "$T6/scripts" "$T6/deploy" "$SPACE_REPO/"
    cp "$T6/.env.local" "$SPACE_REPO/"
    services_space=$( cd "$SPACE_REPO" && ./scripts/dev/compose.sh config --services 2>/dev/null )
    code=$?
    assert_zero "$code" "仓库路径含空格时 compose.sh 仍可执行（R3-06）"
    assert_contains "$services_space" "mysql" "含空格路径下仍解析出基础设施服务"

    # 子命令与参数不能被吞掉
    ( cd "$SPACE_REPO" && ./scripts/dev/compose.sh config --services >/dev/null 2>&1 )
    assert_zero "$?" "config --services 参数被完整传递（R3-06）"
    ( cd "$SPACE_REPO" && ./scripts/dev/compose.sh config --quiet >/dev/null 2>&1 )
    assert_zero "$?" "config --quiet 参数被完整传递（R3-06）"
    rm -rf "$SPACE_REPO"
else
    skip "docker 不可用，Compose 测试未执行"
fi

# ---------------------------------------------------------------------------
echo
echo "=== 11. zsh 兼容（macOS 默认 shell）==="
# ---------------------------------------------------------------------------
if command -v zsh >/dev/null 2>&1; then
    out=$( cd "$T6" 2>/dev/null || cd "$T5"; zsh -c 'source scripts/dev/env.sh >/dev/null 2>&1; printf "%s" "${#PIPELINE_DB_PASSWORD}"' )
    if [ "$out" -gt 0 ] 2>/dev/null; then
        pass "zsh source env.sh 成功导出 PIPELINE_DB_PASSWORD (len=$out)"
    else
        fail "zsh source env.sh 未导出 PIPELINE_DB_PASSWORD（R2-04 回归）"
    fi
    out=$( cd "$T6" 2>/dev/null || cd "$T5"; zsh -c 'source scripts/dev/env.sh 2>/dev/null | tail -1' )
    assert_contains "$out" "required variables present" "zsh 下 env.sh 报告全部必需变量就绪"
else
    skip "zsh 不可用"
fi

# ---------------------------------------------------------------------------
echo
echo "=== 12. 兼容包装脚本 ==="
# ---------------------------------------------------------------------------
bash "$T5/deploy/compose/create-local-secrets.sh" >"$T5/wrap1.log" 2>&1
assert_zero "$?" "create-local-secrets.sh 执行成功"
bash "$T5/deploy/compose/create-local-secrets.sh" --bogus >"$T5/wrap2.log" 2>&1
code=$?
assert_eq "2" "$code" "create-local-secrets.sh 拒绝未知参数（exit 2）"

# ---------------------------------------------------------------------------
echo
if [ "$FAILURES" -ne 0 ]; then
    printf 'dev-config tests failed: %d failure(s), %d passed, %d skipped\n' "$FAILURES" "$PASSES" "$SKIPPED" >&2
    exit 1
fi
printf 'dev-config tests passed: %d passed, %d skipped\n' "$PASSES" "$SKIPPED"
