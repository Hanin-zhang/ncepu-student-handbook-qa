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

cd "$(dirname "$0")/.."
MODE="${1:---apply}"
[[ -f .env ]] && set -a && . ./.env && set +a

DB="${MYSQL_DATABASE:-student_rag}"
ROOT_PW="${MYSQL_ROOT_PASSWORD:?缺少 MYSQL_ROOT_PASSWORD}"
COMPOSE="docker compose"

mysql_exec() {
  $COMPOSE exec -T mysql mysql -uroot -p"$ROOT_PW" -N -B "$DB" -e "$1"
}

mysql_exec "CREATE TABLE IF NOT EXISTS schema_migration (
  filename VARCHAR(255) NOT NULL PRIMARY KEY,
  applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;" >/dev/null

shopt -s nullglob
files=(db/*.sql)
[[ ${#files[@]} -eq 0 ]] && { echo "没有 db/*.sql"; exit 0; }

for f in "${files[@]}"; do
  name="$(basename "$f")"
  if [[ "$(mysql_exec "SELECT COUNT(*) FROM schema_migration WHERE filename='$name';" | tr -d '[:space:]')" != "0" ]]; then
    echo "跳过（已登记）：$name"
    continue
  fi

  if [[ "$MODE" == "--baseline" ]]; then
    mysql_exec "INSERT INTO schema_migration(filename) VALUES('$name');"
    echo "登记（未执行）：$name"
    continue
  fi

  echo "执行：$name"
  $COMPOSE exec -T mysql mysql -uroot -p"$ROOT_PW" "$DB" < "$f"
  mysql_exec "INSERT INTO schema_migration(filename) VALUES('$name');"
done

echo "迁移完成（mode=$MODE）"
