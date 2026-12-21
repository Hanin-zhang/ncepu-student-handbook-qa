#!/usr/bin/env bash
# 数据库迁移（本机 MySQL 或 Java 主机上的 Compose）
#
# 用法：
#   bash scripts/db-migrate.sh --local  # 本机 mysql 客户端，按 Java 的连接配置执行
#   bash db-migrate.sh --baseline       # Compose 仅登记 P09 及之前的脚本
#   bash db-migrate.sh --apply          # Compose 执行尚未登记的脚本（CD 默认）
#
# 约定：
#   · 服务器目录 /opt/student-rag/java，内含 docker-compose.yml、.env、db/*.sql
#   · 用 schema_migration 表记录已执行文件，重复执行安全
set -euo pipefail
MODE="${1:---apply}"
if (( $# > 1 )) || [[ "$MODE" != --local && "$MODE" != --apply && "$MODE" != --baseline ]]; then
  echo "用法：bash $0 [--local|--apply|--baseline]" >&2
  exit 2
fi

# 兼容两种摆放：仓库内 scripts/db-migrate.sh，或服务器上 java/db-migrate.sh
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
if [[ "$MODE" == --local ]]; then
  cd "$SCRIPT_DIR/.."
  migration_dir=java-service/src/main/resources/db
elif [[ -f "$SCRIPT_DIR/docker-compose.yml" ]]; then
  cd "$SCRIPT_DIR"
  migration_dir=db
  compose=(docker compose)
elif [[ -f "$SCRIPT_DIR/../docker-compose.java.yml" ]]; then
  cd "$SCRIPT_DIR/.."
  migration_dir=java-service/src/main/resources/db
  compose=(docker compose -f docker-compose.java.yml)
else
  echo "未找到 Java 的 Docker Compose 配置" >&2
  exit 1
fi
LC_COLLATE=C
shopt -s nullglob
files=("$migration_dir"/*.sql)
if (( ${#files[@]} == 0 )); then
  echo "未找到 SQL 迁移文件：$migration_dir/*.sql" >&2
  exit 1
fi
[[ -f .env ]] && set -a && . ./.env && set +a

if [[ "$MODE" == --local ]]; then
  command -v mysql >/dev/null || { echo "请先安装 MySQL 客户端" >&2; exit 1; }
  # 以 Java 实际连接的库为准。禁止本地模式误连远端。
  url="${JAVA_DB_URL:?缺少 JAVA_DB_URL}"
  local_url='^jdbc:mysql://(127\.0\.0\.1|localhost)(:([0-9]+))?/([a-zA-Z0-9_-]+)$'
  if [[ ! "${url%%\?*}" =~ $local_url ]]; then
    echo "--local 仅支持 jdbc:mysql://127.0.0.1[:端口]/库名 或 localhost" >&2
    exit 1
  fi
  port="${BASH_REMATCH[3]:-3306}"
  DB="${BASH_REMATCH[4]}"
  echo "迁移本机 MySQL 127.0.0.1:$port/$DB"
  mysql_cmd=(mysql --no-defaults --protocol=TCP --host=127.0.0.1 --port="$port"
    --user="${JAVA_DB_USER:?缺少 JAVA_DB_USER}" --default-character-set=utf8mb4)
  : "${JAVA_DB_PASSWORD?缺少 JAVA_DB_PASSWORD}"
else
  DB="${MYSQL_DATABASE:-student_rag}"
  ROOT_PW="${MYSQL_ROOT_PASSWORD:?缺少 MYSQL_ROOT_PASSWORD}"
  mysql_cmd=("${compose[@]}" exec -T mysql mysql -uroot -p"$ROOT_PW")
  # 首次部署时容器可能尚未就绪
  for i in $(seq 1 30); do
    if "${compose[@]}" exec -T mysql mysqladmin ping -h127.0.0.1 -p"$ROOT_PW" --silent >/dev/null 2>&1; then break; fi
    [[ "$i" == "30" ]] && { echo "MySQL 60s 内未就绪"; exit 1; }
    sleep 2
  done
fi

mysql_exec() {
  if [[ "$MODE" == --local ]]; then
    local -x MYSQL_PWD="$JAVA_DB_PASSWORD"
  fi
  "${mysql_cmd[@]}" -N -B --database="$DB" "$@"
}

mysql_exec -e "CREATE TABLE IF NOT EXISTS schema_migration (
  filename VARCHAR(255) NOT NULL PRIMARY KEY,
  applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;" >/dev/null

# 本机可能只手工建过部分表。首次逐个执行幂等 SQL，避免误登记缺失的表。
baseline_legacy=0
if [[ "$MODE" == --apply && "${AUTO_BASELINE:-1}" == "1" ]]; then
  registered="$(mysql_exec -e "SELECT COUNT(*) FROM schema_migration;")"
  business="$(mysql_exec -e "SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema=DATABASE() AND table_name<>'schema_migration';")"
  if [[ "$registered" == "0" && "$business" != "0" ]]; then
    echo "检测到已有 $business 张表但无迁移记录 → 登记 P09 及之前的脚本"
    baseline_legacy=1
  fi
fi

for f in "${files[@]}"; do
  name="$(basename "$f")"
  [[ "$name" =~ ^[a-zA-Z0-9_.-]+\.sql$ ]] || { echo "无效迁移文件名：$name" >&2; exit 1; }
  registered="$(mysql_exec -e "SELECT COUNT(*) FROM schema_migration WHERE filename='$name';")"
  if [[ "$registered" != "0" ]]; then
    echo "跳过（已登记）：$name"
    continue
  fi

  if [[ "$MODE" == "--baseline" || "$baseline_legacy" == "1" ]]; then
    case "$name" in
      p0[0-9]_*.sql)
        mysql_exec -e "INSERT INTO schema_migration(filename) VALUES('$name');"
        echo "登记（未执行）：$name"
        continue
        ;;
    esac
    if [[ "$MODE" == "--baseline" ]]; then
      echo "等待 --apply：$name"
      continue
    fi
  fi

  echo "执行：$name"
  mysql_exec < "$f"
  mysql_exec -e "INSERT INTO schema_migration(filename) VALUES('$name');"
done

echo "迁移完成（mode=${MODE}）"
