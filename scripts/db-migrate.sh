#!/usr/bin/env bash
# 数据库迁移（在 Java 主机上执行；由 CD 或人工触发）
#
# 用法：
#   bash db-migrate.sh --baseline   # 只登记现有脚本，不执行（首次接入已存在的库时用）
#   bash db-migrate.sh --apply      # 执行尚未登记的脚本
#
# 约定：
#   · 工作目录 /opt/student-rag/java，内含 docker-compose.yml、.env、db/*.sql
#   · 用 schema_migration 表记录已执行文件，重复执行安全
set -euo pipefail

# 兼容两种摆放：仓库内 scripts/db-migrate.sh，或服务器上 java/db-migrate.sh
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
if [[ -f "$SCRIPT_DIR/docker-compose.yml" ]]; then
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
MODE="${1:---apply}"
shopt -s nullglob
files=("$migration_dir"/*.sql)
if (( ${#files[@]} == 0 )); then
  echo "未找到 SQL 迁移文件：$migration_dir/*.sql" >&2
  exit 1
fi
[[ -f .env ]] && set -a && . ./.env && set +a

DB="${MYSQL_DATABASE:-student_rag}"
ROOT_PW="${MYSQL_ROOT_PASSWORD:?缺少 MYSQL_ROOT_PASSWORD}"

mysql_exec() {
  "${compose[@]}" exec -T mysql mysql -uroot -p"$ROOT_PW" -N -B "$DB" -e "$1"
}

# 等 MySQL 可连接（首次部署时容器刚起）
for i in $(seq 1 30); do
  if "${compose[@]}" exec -T mysql mysqladmin ping -h127.0.0.1 -p"$ROOT_PW" --silent >/dev/null 2>&1; then break; fi
  [[ "$i" == "30" ]] && { echo "MySQL 60s 内未就绪"; exit 1; }
  sleep 2
done

mysql_exec "CREATE TABLE IF NOT EXISTS schema_migration (
  filename VARCHAR(255) NOT NULL PRIMARY KEY,
  applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;" >/dev/null

# 自动基线：库里已有业务表、但 schema_migration 是空的（首次接入既有库），
# 先把现有脚本登记为"已执行"，避免重复 CREATE/ALTER 报错。
registered="$(mysql_exec "SELECT COUNT(*) FROM schema_migration;" | tr -d '[:space:]')"
business="$(mysql_exec "SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema='$DB' AND table_name<>'schema_migration';" | tr -d '[:space:]')"
if [[ "$registered" == "0" && "$business" != "0" && "${AUTO_BASELINE:-1}" == "1" ]]; then
  echo "检测到已有 $business 张表但无迁移记录 → 登记 P09 及之前的脚本"
  baseline_legacy=1
fi

for f in "${files[@]}"; do
  name="$(basename "$f")"
  if [[ "$(mysql_exec "SELECT COUNT(*) FROM schema_migration WHERE filename='$name';" | tr -d '[:space:]')" != "0" ]]; then
    echo "跳过（已登记）：$name"
    continue
  fi

  if [[ "$MODE" == "--baseline" || "${baseline_legacy:-0}" == "1" ]]; then
    case "$name" in
      p0[0-9]_*.sql)
        mysql_exec "INSERT INTO schema_migration(filename) VALUES('$name');"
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
  "${compose[@]}" exec -T mysql mysql -uroot -p"$ROOT_PW" "$DB" < "$f"
  mysql_exec "INSERT INTO schema_migration(filename) VALUES('$name');"
done

echo "迁移完成（mode=$MODE）"
