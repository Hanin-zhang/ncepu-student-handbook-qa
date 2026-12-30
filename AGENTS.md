# 本地开发与交付

- 每次编写或修改完成后，验证本次改动并提交本地 Git commit。仅提交当前任务相关改动，保留工作区其他修改。除非用户另有要求，不推送远端。
- 本机 MySQL 为测试环境。单元测试或联调需要数据库时，可直接使用项目本地数据库，优先使用独立测试数据。
- 本地测试需要用llm模型时可以直接使用，免费额度。

# 数据库变更

- 凡涉及 MySQL 表、字段、索引、约束或已有数据变更，必须在同一次交付中向 `java-service/src/main/resources/db/` 新增独立的 `pNN_描述.sql` 迁移文件。按文件名排序，保证依赖先执行。
- 迁移应兼容 MySQL 8.0，支持空库初始化、存量库升级和失败后重跑。检查已有结构，避免重复增加字段、索引或数据。
- CD 会同步该目录并在 Java 启动前运行 `bash db-migrate.sh --apply`。`schema_migration` 按文件名登记，已发布的脚本需要修正时用新文件追加迁移。
- 交付前核对实体、Mapper 和 SQL，验证目标结构与重复执行。直连本机 MySQL 使用 `bash scripts/db-migrate.sh --local`，Compose 使用 `bash scripts/db-migrate.sh --apply`。
