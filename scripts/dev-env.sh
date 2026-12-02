#!/usr/bin/env bash
# 把仓库根的 .env 导出到当前 shell，供"直接跑"的场景使用。
#
#   source scripts/dev-env.sh && cd java-service && mvn spring-boot:run
#
# 为什么需要它：Python 侧 Settings 会自己读 .env（P05 起），但 Java 的
# ${VAR} 占位符只认进程环境变量，docker compose 才会读 .env。这个脚本补上那一环。
#
# 必须在**当前 shell** 里 source（而不是执行），否则变量导出不到父进程。
#**这是项目的环境加载脚本，自动找到项目根目录的 `.env`，
#把里面配置全部导出成环境变量给后面程序（python -m app）使用，
#并且打印加载了多少条配置，找不到就提示复制模板。**

set -a
if [ -f "$(dirname "${BASH_SOURCE[0]}")/../.env" ]; then
  # shellcheck disable=SC1091
  . "$(dirname "${BASH_SOURCE[0]}")/../.env"
  echo "✅ 已从 .env 导入 $(grep -cE '^[A-Z_]+=' "$(dirname "${BASH_SOURCE[0]}")/../.env") 个变量"
else
  echo "⚠️  未找到 .env；先执行 cp .env.example .env 并填写" >&2
fi
set +a
