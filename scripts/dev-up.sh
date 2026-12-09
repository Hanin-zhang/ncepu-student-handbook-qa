#!/usr/bin/env bash
# 一键起联调环境：Python gRPC + Java 服务 + 前端 dev server。
#
# 用法：
#   bash scripts/dev-up.sh
#   bash scripts/dev-up.sh --no-python     # 只起 Java + web（问答会走 error 帧）
#   bash scripts/dev-up.sh --no-qdrant     # 明确不启 Qdrant（检索会失败）
#   bash scripts/dev-up.sh --no-web        # 只起后端
#
# 日志：.dev-logs/{python,java,web}.log
# 停止：Ctrl+C（会一起停掉三个进程）
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOG_DIR="$ROOT/.dev-logs"
mkdir -p "$LOG_DIR"

START_QDRANT=1
START_PYTHON=1
START_JAVA=1
START_WEB=1
# 默认把 java + python 的日志实时打到终端；--logs=java,python,web,qdrant 可选，--quiet 关闭
STREAM_LOGS="java,python"
for arg in "$@"; do
  case "$arg" in
    --no-qdrant) START_QDRANT=0 ;;
    --no-python) START_PYTHON=0 ;;
    --no-java)   START_JAVA=0 ;;
    --no-web)    START_WEB=0 ;;
    --quiet)     STREAM_LOGS="" ;;
    --logs=*)    STREAM_LOGS="${arg#--logs=}" ;;
    *) echo "未知参数: $arg"; exit 1 ;;
  esac
done

# ---- 读取 .env（用 python 解析，避免行内注释/空格导致 source 失败）----
if [[ ! -f "$ROOT/.env" ]]; then
  echo "❌ 缺少 $ROOT/.env（可从 .env.example 复制）"; exit 1
fi
eval "$(python3 - "$ROOT/.env" <<'PY'
import pathlib, re, shlex, sys
text = pathlib.Path(sys.argv[1]).read_text()
for key, value in re.findall(r'^([A-Z][A-Z0-9_]*)=(.*)$', text, re.M):
    value = value.split(' #')[0].strip()
    if value:
        print(f"export {key}={shlex.quote(value)}")
PY
)"

# ---- 联调必须的兜底值 ----
export CORS_ALLOWED_ORIGINS="${CORS_ALLOWED_ORIGINS:-http://127.0.0.1:5173,http://localhost:5173}"
export JWT_BLACKLIST_ENABLED="${JWT_BLACKLIST_ENABLED:-false}"     # 空值会绑定失败
export SPRING_THREADS_VIRTUAL_ENABLED="${SPRING_THREADS_VIRTUAL_ENABLED:-true}"
export P08_ADMIN_USERNAME="${P08_ADMIN_USERNAME:-admin}"
export P08_ADMIN_PASSWORD="${P08_ADMIN_PASSWORD:-Admin@12345}"
export JWT_EXPIRE_SECONDS="${JWT_EXPIRE_SECONDS:-7200}"

PIDS=()
cleanup() {
  echo
  echo "==> 停止服务…"
  for pid in "${PIDS[@]:-}"; do
    [[ -n "$pid" ]] && kill "$pid" 2>/dev/null
  done
  wait 2>/dev/null
  echo "==> 已停止"
}
trap cleanup EXIT INT TERM

QDRANT_BIN="$HOME/.local/bin/qdrant"
# 不要放 /tmp：macOS 会清理，向量一丢就要重新入库
QDRANT_STORAGE="${QDRANT_STORAGE_PATH:-$ROOT/.dev-data/qdrant}"

start_qdrant() {
  if nc -z 127.0.0.1 6333 2>/dev/null; then
    echo "==> Qdrant 已在运行（6333），跳过"
    return
  fi
  if [[ ! -x "$QDRANT_BIN" ]]; then
    echo "==> ⚠️ 未找到 ${QDRANT_BIN}，跳过 Qdrant（检索会失败：RAG_UNAVAILABLE）"
    return
  fi
  echo "==> 启动 Qdrant（6333，存储 ${QDRANT_STORAGE}）…"
  mkdir -p "$QDRANT_STORAGE"
  (
    cd "$QDRANT_STORAGE"
    QDRANT__STORAGE__STORAGE_PATH="$QDRANT_STORAGE" \
    QDRANT__SERVICE__HTTP_PORT=6333 \
    QDRANT__SERVICE__GRPC_PORT=6334 \
    QDRANT__TELEMETRY_DISABLED=true \
    exec "$QDRANT_BIN"
  ) > "$LOG_DIR/qdrant.log" 2>&1 &
  PIDS+=($!)
}

start_python() {
  echo "==> 启动 Python gRPC（50051）…"
  (cd "$ROOT/python-rag" && exec .venv/bin/python -m app) > "$LOG_DIR/python.log" 2>&1 &
  PIDS+=($!)
}

start_java() {
  echo "==> 启动 Java（8080）…（先跑两次 generate-sources，规避本地 protobuf 生成空目录的坑）"
  (
    cd "$ROOT/java-service"
    mvn -q generate-sources && mvn -q generate-sources
    exec mvn -q -DskipTests spring-boot:run
  ) > "$LOG_DIR/java.log" 2>&1 &
  PIDS+=($!)
}

start_web() {
  echo "==> 启动前端 dev server（5173）…"
  (cd "$ROOT/web" && exec npx vite --port 5173 --host 127.0.0.1) > "$LOG_DIR/web.log" 2>&1 &
  PIDS+=($!)
}

# 把选中的日志文件实时聚合到终端，并按 [service] 加前缀。
# 用 tail -F 而不是 tail -f：日志文件被重建时也能跟上。
stream_logs() {
  # --quiet 时 STREAM_LOGS 为空；bash 3.2 下空数组 "${arr[@]}" 在 set -u 时会报
  # unbound variable，直接返回最稳。
  [[ -z "${STREAM_LOGS}" ]] && return
  local files=()
  local name
  IFS=',' read -ra want <<< "$STREAM_LOGS"
  for name in "${want[@]+"${want[@]}"}"; do
    name="$(echo "$name" | tr -d ' ')"
    [[ -z "$name" ]] && continue
    files+=("$LOG_DIR/$name.log")
  done
  [[ ${#files[@]} -eq 0 ]] && return

  echo "==> 实时日志：${STREAM_LOGS}（Ctrl+C 停止全部服务）"
  tail -n +1 -F "${files[@]}" 2>/dev/null | awk '
    /^==> .* <==$/ {
      line = $0
      sub(/^==> /, "", line); sub(/ <==$/, "", line)
      n = split(line, parts, "/"); svc = parts[n]; sub(/\.log$/, "", svc)
      next
    }
    { print "[" svc "] " $0; fflush() }
  ' &
  PIDS+=($!)
}

wait_port() {
  local port="$1" name="$2" tries="${3:-90}"
  for _ in $(seq 1 "$tries"); do
    if nc -z 127.0.0.1 "$port" 2>/dev/null; then
      echo "    ✅ ${name} 就绪（:${port}）"
      return 0
    fi
    sleep 1
  done
  echo "    ❌ ${name} 30s 内未就绪，见 $LOG_DIR/${name}.log"
  return 1
}

[[ "$START_QDRANT" == 1 ]] && start_qdrant
[[ "$START_PYTHON" == 1 ]] && start_python
[[ "$START_JAVA" == 1 ]] && start_java
[[ "$START_WEB" == 1 ]] && start_web

echo
echo "==> 等待就绪…"
[[ "$START_QDRANT" == 1 ]] && wait_port 6333 qdrant 40
[[ "$START_PYTHON" == 1 ]] && wait_port 50051 python 60
[[ "$START_JAVA" == 1 ]] && wait_port 8080 java 120
[[ "$START_WEB" == 1 ]] && wait_port 5173 web 60

cat <<EOF

================ 联调环境 ================
登录页      http://127.0.0.1:5173/login
问答页      http://127.0.0.1:5173/chat
管理后台    http://127.0.0.1:5173/admin/documents
管理员账号  ${P08_ADMIN_USERNAME} / ${P08_ADMIN_PASSWORD}

日志
  tail -f $LOG_DIR/python.log
  tail -f $LOG_DIR/java.log
  tail -f $LOG_DIR/qdrant.log
  tail -f $LOG_DIR/web.log

停止：Ctrl+C
==========================================
EOF

stream_logs

wait
