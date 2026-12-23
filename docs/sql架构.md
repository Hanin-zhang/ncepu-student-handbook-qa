# 学生手册 RAG 数据库架构说明（MySQL）

> **文档信息**
>
> - 生成日期：2026-12-23
> - 分析对象：`student-rag` 仓库（分支 `hanin`，HEAD `7708b57`）
> - 分析方式：使用 codebase-memory-mcp 对项目建立/刷新索引（6274 节点、22721 边，其中 `Table` 节点 12 个），再逐文件核对迁移脚本、实体类、Mapper 注解 SQL、迁移执行脚本与运行配置
> - 权威口径：**以代码库实际定义为准**（`java-service/src/main/resources/db/*.sql` 按文件名顺序叠加后的最终结构）；与设计文档（`docs/02-总体设计.md`、`docs/03-详细设计技术方案.md`）不一致处已在 §2.4 单列
> - 未直连 MySQL 实例执行 `SHOW CREATE TABLE` 核对，最终结构由迁移脚本推导（见 §5 不确定点）

---

## 1. 总体概览

### 1.1 数据库实例与约定

| 项     | 值                                                                                                                               | 来源                                                                                                |
| ----- | ------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------- |
| 数据库产品 | MySQL 8.0（镜像 `mysql:8.0`）                                                                                                       | `docker-compose.java.yml`、`deploy/multi-host/java/docker-compose.yml`                             |
| 默认库名  | `student_rag`（`MYSQL_DATABASE` 可覆盖）                                                                                             | `docker-compose.java.yml:23`、`deploy/multi-host/java/docker-compose.yml:14`                       |
| 存储引擎  | `InnoDB`（所有表显式指定）                                                                                                               | 各建表脚本                                                                                             |
| 字符集   | `utf8mb4`                                                                                                                       | 各建表脚本；生产 Compose 显式设置 `--character-set-server=utf8mb4`                                            |
| 排序规则  | `utf8mb4_0900_ai_ci`（`user_daily_quota`、`schema_migration` 未显式指定，随库/服务器默认，MySQL 8 默认即 `utf8mb4_0900_ai_ci`）                     | 各建表脚本                                                                                             |
| 时间类型  | `DATETIME(3)`；设计约定存 UTC（`docs/02-总体设计.md` §6.3）                                                                                 | 各建表脚本                                                                                             |
| 主键策略  | 业务表 `BIGINT UNSIGNED AUTO_INCREMENT`；`doc_document.id` 为 UUID 字符串                                                               | `p05_document.sql:18`、`p09_chat.sql`                                                              |
| 外键    | **全部表均不建物理外键**，一致性由应用层保证                                                                                                        | `p05_document.sql:10`、`p07_banned_word.sql:9`、`p08_audit.sql:8`、`docs/03-详细设计技术方案.md` §6 索引设计说明末条 |
| 物理库约束 | 无 `FOREIGN KEY`、无 `CHECK`、无触发器、无视图、无存储过程                                                                                        | 全仓检索确认                                                                                            |
| 连接配置  | `JAVA_DB_URL` 默认 `jdbc:mysql://127.0.0.1:3306/student_rag?...&serverTimezone=UTC`；生产 Compose 覆盖为 `serverTimezone=Asia/Shanghai` | `application.yml:65`、`deploy/multi-host/java/docker-compose.yml:36`                               |
| ORM   | MyBatis-Plus（`map-underscore-to-camel-case: true`，`id-type: auto`）                                                              | `application.yml:87-93`                                                                           |
| 访问边界  | **Java 独占读写 MySQL**；Python RAG 不直连 MySQL（向量与正文在 Qdrant）                                                                         | 全仓检索 `python-rag` 无 MySQL 驱动/连接；`docs/02-总体设计.md` §6.2.9                                          |

### 1.2 表分组与清单

共 **13 张表**：12 张业务表 + 1 张迁移工具表。codebase-memory-mcp 的 `Table` 节点覆盖 12 张业务表（`schema_migration` 由 Shell 脚本动态创建，不在 SQL 迁移文件中，故未被索引为 Table 节点）。

| 分组      | 表名                        | 用途一句话                            | 定义来源                                                                |
| ------- | ------------------------- | -------------------------------- | ------------------------------------------------------------------- |
| 认证与权限   | `sys_user`                | 用户账号（用户名/邮箱/密码哈希/头像/状态）          | `p08_auth.sql`                                                      |
| 认证与权限   | `sys_role`                | 角色定义（STUDENT / ADMIN / REVIEWER） | `p08_auth.sql`                                                      |
| 认证与权限   | `sys_user_role`           | 用户-角色关联（联合主键）                    | `p08_auth.sql`                                                      |
| 认证与权限   | `email_verification_code` | 邮箱验证码（只存 SHA-256 哈希）             | `p08_email_avatar.sql`                                              |
| 文档与知识库  | `doc_document`            | 文档元数据与入库状态机                      | `p05_document.sql` + `p18` + `p19`                                  |
| 文档与知识库  | `doc_chunk_meta`          | 分块清单（只存定位信息，不存正文）                | `p05_document.sql`                                                  |
| 问答会话    | `chat_session`            | 问答会话（标题、模型、记忆开关、逻辑删除）            | `p09_chat.sql` + `p11_session_title.sql` + `p11_session_memory.sql` |
| 问答会话    | `chat_message`            | 问答消息（USER / ASSISTANT 各一行）       | `p09_chat.sql` + `p17_daily_quota.sql`                              |
| 问答会话    | `chat_citation`           | 答案引用来源（快照）                       | `p09_chat.sql`                                                      |
| 配额      | `user_daily_quota`        | 用户每日提问次数（联合主键）                   | `p17_daily_quota.sql`                                               |
| 内容安全与审计 | `banned_word`             | 违禁词表（QUESTION / ANSWER / BOTH）   | `p07_banned_word.sql`                                               |
| 内容安全与审计 | `audit_log`               | 审计日志（脱敏 JSON）                    | `p08_audit.sql`                                                     |
| 迁移工具    | `schema_migration`        | 迁移脚本执行登记表                        | `scripts/db-migrate.sh:79-82`                                       |

### 1.3 总体 ER 图

> 图中列出每张表的**主键、关联键与核心业务字段**（类型为简化写法，完整字段与索引见 §3）；所有关系线均为**应用层逻辑关系**，数据库层未建外键约束。



```mermaid
erDiagram
    sys_user {
        bigint id PK "主键 自增"
        varchar username UK "登录名"
        varchar email UK "邮箱 可空"
        varchar password_hash "BCrypt 哈希 可空"
        varchar display_name "展示名"
        varchar icon "头像 object key"
        tinyint status "1 启用 0 禁用"
        datetime created_at "创建时间"
        datetime updated_at "更新时间"
        datetime last_login_at "最近登录"
    }
    sys_role {
        bigint id PK "主键 自增"
        varchar code UK "STUDENT ADMIN REVIEWER"
        varchar name "角色名"
        varchar description "描述"
        datetime created_at "创建时间"
    }
    sys_user_role {
        bigint user_id PK "用户"
        bigint role_id PK "角色"
    }
    email_verification_code {
        bigint id PK "主键 自增"
        varchar email "目标邮箱"
        char code_hash "SHA-256 验证码哈希"
        varchar purpose "LOGIN"
        tinyint attempts "已尝试验证次数"
        tinyint used "1 已使用"
        datetime expires_at "过期时间"
        varchar ip "请求方 IP"
        datetime created_at "创建时间"
    }
    chat_session {
        bigint id PK "主键 自增"
        bigint user_id "归属用户"
        varchar title "会话标题"
        varchar title_source "AUTO 或 USER"
        varchar model_id "会话级模型 id 可空"
        tinyint deleted "逻辑删除"
        datetime created_at "创建时间"
        datetime updated_at "最近活跃"
        tinyint memory_enabled "长期记忆开关 默认 0"
    }
    chat_message {
        bigint id PK "主键 自增"
        bigint session_id "所属会话"
        bigint user_id "提问用户"
        varchar role "USER 或 ASSISTANT"
        mediumtext content "正文 可空"
        varchar status "PENDING OK REFUSED ERROR"
        varchar refusal_reason "拒答原因 可空"
        varchar model_id "实际使用的模型 id"
        varchar trace_id "请求追踪 幂等键之一"
        int latency_ms "生成耗时 ms"
        datetime created_at "创建时间"
        date quota_date "计次日期 可空"
    }
    chat_citation {
        bigint id PK "主键 自增"
        bigint message_id "所属答案消息"
        varchar doc_id "来源文档"
        varchar title "文档标题"
        varchar section_path "章节路径"
        varchar clause "条款编号"
        varchar source "来源说明"
        varchar version "文档版本"
        int chunk_index "分块序号"
        decimal score "相似度"
        int rank_no "展示顺序"
        varchar snippet "命中摘要"
        datetime created_at "创建时间"
    }
    doc_document {
        varchar id PK "UUID document_id"
        varchar file_name "原始文件名"
        varchar title "文档标题 可空"
        varchar version "版本 默认 v1"
        varchar source "来源说明 可空"
        varchar permission "一期占位 默认 ALL"
        varchar mime_type "标准 MIME 128"
        bigint size_bytes "字节数"
        char sha256 "整文件摘要"
        varchar status "入库状态机"
        varchar error_message "失败原因"
        int chunk_count "分块数"
        bigint uploader_id "上传管理员"
        datetime created_at "上传时间"
        datetime updated_at "更新时间"
        varchar delete_attempt_id "最近删除操作 ID"
        bigint deleted_by "最近发起删除的管理员"
        datetime deleted_at "删除完成时间"
    }
    doc_chunk_meta {
        bigint id PK "主键 自增"
        varchar doc_id "所属文档"
        int chunk_index "块序号"
        varchar section_path "章节路径"
        varchar clause "条款编号"
        varchar qdrant_point_id "向量点 ID"
        int token_count "Token 数"
        datetime created_at "创建时间"
    }
    audit_log {
        bigint id PK "主键 自增"
        bigint user_id "操作人 可空"
        varchar action "动作码"
        varchar resource_type "资源类型 可空"
        varchar resource_id "资源标识 可空"
        json detail "附加信息 已脱敏"
        varchar ip "客户端 IP 可空"
        varchar user_agent "客户端标识 可空"
        varchar result "SUCCESS 或 FAIL"
        varchar trace_id "追踪号 可空"
        datetime created_at "创建时间"
    }
    banned_word {
        bigint id PK "主键 自增"
        varchar word "词条"
        varchar scope "QUESTION ANSWER BOTH"
        varchar match_type "一期仅 CONTAINS"
        tinyint enabled "是否启用"
        bigint created_by "创建管理员 可空"
        datetime created_at "创建时间"
        datetime updated_at "更新时间"
    }
    user_daily_quota {
        bigint user_id PK "用户"
        date quota_date PK "业务自然日"
        int used_count "已用次数 含在途"
        datetime created_at "创建时间"
        datetime updated_at "更新时间"
    }
    schema_migration {
        varchar filename PK "迁移文件名"
        timestamp applied_at "登记时间"
    }

    sys_user ||--o{ sys_user_role : "拥有"
    sys_role ||--o{ sys_user_role : "被授予"
    sys_user ||--o{ chat_session : "拥有会话"
    chat_session ||--o{ chat_message : "包含消息"
    sys_user ||--o{ chat_message : "提问"
    chat_message ||--o{ chat_citation : "附带引用"
    doc_document ||--o{ chat_citation : "被引用 逻辑快照"
    sys_user ||--o{ doc_document : "上传"
    doc_document ||--o{ doc_chunk_meta : "拆分分块"
    sys_user ||--o{ banned_word : "创建"
    sys_user ||--o{ audit_log : "产生"
    sys_user ||--o{ user_daily_quota : "每日配额"
    chat_message }o--o| user_daily_quota : "计次与退回 按 user_id 与 quota_date"
    sys_user ||--o{ email_verification_code : "按 email 关联 非外键"
```

### 1.4 数据库架构与访问关系图

```mermaid
flowchart TB
    subgraph auth["认证与权限"]
        t_sys_user["sys_user<br/>用户"]
        t_sys_role["sys_role<br/>角色"]
        t_sys_user_role["sys_user_role<br/>用户角色关联"]
        t_email_code["email_verification_code<br/>邮箱验证码"]
    end
    subgraph docs["文档与知识库"]
        t_doc_document["doc_document<br/>文档元数据与状态机"]
        t_doc_chunk_meta["doc_chunk_meta<br/>分块清单"]
    end
    subgraph chat["问答会话"]
        t_chat_session["chat_session<br/>会话"]
        t_chat_message["chat_message<br/>消息"]
        t_chat_citation["chat_citation<br/>引用来源"]
    end
    subgraph quota["配额"]
        t_user_daily_quota["user_daily_quota<br/>每日提问次数"]
    end
    subgraph guard["内容安全与审计"]
        t_banned_word["banned_word<br/>违禁词"]
        t_audit_log["audit_log<br/>审计日志"]
    end
    subgraph ops["迁移工具"]
        t_schema_migration["schema_migration<br/>迁移登记"]
    end

    qdrant[("Qdrant 向量库<br/>campus_policy_chunks<br/>向量 + 正文 payload")]
    java["Java 服务<br/>MyBatis-Plus / 注解 SQL"]
    python["Python RAG 服务<br/>gRPC"]

    java -->|"读写"| auth
    java -->|"读写"| docs
    java -->|"读写"| chat
    java -->|"读写"| quota
    java -->|"读写"| guard
    java -->|"迁移脚本登记"| ops
    java -->|"gRPC 入库与问答"| python
    python -.->|"写入向量与正文 payload"| qdrant
    t_doc_chunk_meta -.->|"qdrant_point_id 逻辑对应"| qdrant
    t_doc_document -.->|"doc_id 过滤与删除"| qdrant
```

**说明**

- MySQL 仅由 Java 访问；Python 侧依赖只有 `qdrant-client`（`python-rag/requirements.txt:27`），不连接 MySQL。
- `doc_document` 是文档主数据的唯一权威来源；`doc_chunk_meta` 是人工核对分块与溯源用的冗余定位表，检索链路不依赖它（`docs/02-总体设计.md` §6.2.7）。
- `doc_chunk_meta.qdrant_point_id` 与 Qdrant 中点的 ID 一一对应，一致性由入库流程和测试保证（行数 == `chunk_count` == Qdrant 点数）。


### 1.5 表间逻辑关系汇总

> 数据库层**没有任何物理外键**（全部迁移脚本均无 `FOREIGN KEY` 定义，且 `p05`/`p07`/`p08_audit`/`p09` 注释与 `docs/03` §6 明确「不建外键」）。下表为应用层维护的逻辑引用关系。

| 序号 | 从表.字段                                | 目标表.字段                                               | 基数          | 关系说明                                                                                                      | 删除/变更行为（代码）                                                                      |
| -- | ------------------------------------ | ---------------------------------------------------- | ----------- | --------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------- |
| 1  | `sys_user_role.user_id`              | `sys_user.id`                                        | N:1         | 用户拥有的角色关联                                                                                                 | `SysUserRoleMapper.deleteByUserId` 删除用户时清关联（代码显式调用）                              |
| 2  | `sys_user_role.role_id`              | `sys_role.id`                                        | N:1         | 角色被授予给用户                                                                                                  | 角色为种子数据，无删除入口                                                                    |
| 3  | `chat_session.user_id`               | `sys_user.id`                                        | N:1         | 会话归属用户，越权校验依据                                                                                             | 会话逻辑删除（`deleted=1`），不物理删除                                                        |
| 4  | `chat_message.session_id`            | `chat_session.id`                                    | N:1         | 消息所属会话                                                                                                    | 随会话保留；会话删除为逻辑删除                                                                  |
| 5  | `chat_message.user_id`               | `sys_user.id`                                        | N:1         | 提问用户（冗余便于按用户查日志）                                                                                          | —                                                                                |
| 6  | `chat_citation.message_id`           | `chat_message.id`                                    | N:1         | 引用所属答案消息（仅 `status=OK` 时写入）                                                                               | 随消息保留                                                                            |
| 7  | `chat_citation.doc_id`               | `doc_document.id`                                    | N:1（弱引用）    | 引用来源文档；引用行是**历史快照**，文档删除后不删除引用                                                                            | 删除文档只清 `doc_chunk_meta`，不删 `chat_citation`（`DocumentDeletionService.java:85-94`） |
| 8  | `doc_chunk_meta.doc_id`              | `doc_document.id`                                    | N:1         | 文档的分块清单                                                                                                   | 文档删除成功事务内 `chunks.deleteByDocId(id)`；重传/重切时先删后批量 upsert                          |
| 9  | `doc_document.uploader_id`           | `sys_user.id`                                        | N:1         | 上传管理员（`P05` 曾以 `0` 占位，`P08` 后为登录用户）                                                                       | —                                                                                |
| 10 | `doc_document.deleted_by`            | `sys_user.id`                                        | N:1         | 最近发起删除的管理员                                                                                                | 删除 claim 时写入；删除成功保留                                                              |
| 11 | `banned_word.created_by`             | `sys_user.id`                                        | N:1         | 创建词条的管理员（可空）                                                                                              | —                                                                                |
| 12 | `audit_log.user_id`                  | `sys_user.id`                                        | N:1（可空）     | 操作人；系统动作/登录失败可空                                                                                           | 日志只增不删                                                                           |
| 13 | `user_daily_quota.user_id`           | `sys_user.id`                                        | N:1         | 用户每日提问额度记录                                                                                                | 只增改，无删除入口                                                                        |
| 14 | `chat_message.(user_id, quota_date)` | `user_daily_quota.(user_id, quota_date)`             | N:0..1      | 已计次 `ASSISTANT` 消息关联当天配额；退回时按原 `quota_date` 回减                                                            | `DailyQuotaMapper.refund` 通过 JOIN 同时清空 `m.quota_date` 并 `used_count - 1`         |
| 15 | `email_verification_code.email`      | `sys_user.email`                                     | N:0..1（弱关联） | 验证码按邮箱关联，允许未注册邮箱先收码，**无外键**                                                                               | 验证码一次性使用，按时间过期；不级联                                                               |
| 16 | `doc_chunk_meta.qdrant_point_id`     | Qdrant point（外部）                                     | N:1（外部）     | 向量点 ID：`uuid5(NAMESPACE_URL, "{doc_id}:{version}:{chunk_index}")` 生成的确定性 UUID（`QdrantStore.point_id_for`） | 文档删除时 Python 侧按 `doc_id` 删除向量点                                                   |
| 17 | `audit_log.trace_id`                 | `chat_message.trace_id`                              | 逻辑关联        | 同一请求的审计与消息可通过 trace 对账（无约束）                                                                               | —                                                                                |
| 18 | `audit_log.resource_id`              | 多态（`DOCUMENT`/`USER`/`BANNED_WORD`/`CHAT_MESSAGE` 等） | 多态弱引用       | 资源类型由 `resource_type` 区分                                                                                  | —                                                                                |

---

## 2. 迁移脚本与版本演进

### 2.1 迁移执行机制

来源：`scripts/db-migrate.sh`（全文 124 行）。

| 项     | 说明                                                                                                                                    |
| ----- | ------------------------------------------------------------------------------------------------------------------------------------- |
| 模式    | `--local`（本机 mysql 客户端，读 `JAVA_DB_URL` 且仅允许 `127.0.0.1`/`localhost`）、`--apply`（Compose，CD 默认）、`--baseline`（Compose 仅登记 P09 及之前脚本，不执行） |
| 执行目录  | 仓库内 `java-service/src/main/resources/db`；服务器 `db/` 或 `java-service/src/main/resources/db`                                             |
| 排序    | 按文件名排序（脚本设置 `LC_COLLATE=C`）                                                                                                           |
| 登记表   | 启动时 `CREATE TABLE IF NOT EXISTS schema_migration`；已登记文件跳过                                                                             |
| 幂等    | 建表用 `CREATE TABLE IF NOT EXISTS`；加列/加索引先查 `information_schema` 再 `PREPARE/EXECUTE`（MySQL 8.0 不支持 `ADD COLUMN IF NOT EXISTS`）          |
| 基线    | `--apply` 时若 `schema_migration` 为空但库中已有业务表，自动把 `p0[0-9]_*.sql`（`p05`/`p07`/`p08`/`p09`）登记为已执行（不执行 SQL）；`p11` 及之后脚本仍需正常执行              |
| 文件名校验 | 仅允许 `^[a-zA-Z0-9_.-]+\.sql$`                                                                                                          |
| 失败行为  | 某个脚本执行失败则不写入 `schema_migration`，修复后重跑会再次执行（依赖脚本自身幂等）                                                                                  |

### 2.2 迁移文件清单（按执行顺序）

| 顺序 | 文件名                          | 作用                                                       | 涉及表 / 变更                                                                                                    | 幂等策略                                                                               |
| -- | ---------------------------- | -------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------- |
| 1  | `p05_document.sql`           | 建文档元数据与分块清单表                                             | 新建 `doc_document`、`doc_chunk_meta`                                                                          | `CREATE TABLE IF NOT EXISTS`                                                       |
| 2  | `p07_banned_word.sql`        | 建违禁词表                                                    | 新建 `banned_word`                                                                                            | `CREATE TABLE IF NOT EXISTS`                                                       |
| 3  | `p08_audit.sql`              | 建审计日志表                                                   | 新建 `audit_log`                                                                                              | `CREATE TABLE IF NOT EXISTS`                                                       |
| 4  | `p08_auth.sql`               | 建用户/角色/用户角色关联并写入 3 个角色种子                                 | 新建 `sys_user`、`sys_role`、`sys_user_role`；`INSERT IGNORE` 种子（STUDENT/ADMIN/REVIEWER）                         | 建表 IF NOT EXISTS；种子 `INSERT IGNORE` 依赖 `uk_code`                                   |
| 5  | `p08_email_avatar.sql`       | 建邮箱验证码表                                                  | 新建 `email_verification_code`                                                                                | `CREATE TABLE IF NOT EXISTS`                                                       |
| 6  | `p08_email_avatar_alter.sql` | 存量库补 `sys_user.email`、`uk_email`，并把 `password_hash` 改为可空 | `sys_user`（`email` 列、`uk_email` 唯一索引、`password_hash` 可空）                                                    | 查 `information_schema.COLUMNS/STATISTICS` 后 `PREPARE/EXECUTE`；`MODIFY COLUMN` 本身幂等 |
| 7  | `p08_profile.sql`            | 存量库补 `sys_user.icon`                                     | `sys_user`（`icon` 列）                                                                                        | 查 `information_schema.COLUMNS` 后 `PREPARE/EXECUTE`                                 |
| 8  | `p09_chat.sql`               | 建会话、消息、引用三表                                              | 新建 `chat_session`、`chat_message`、`chat_citation`                                                            | `CREATE TABLE IF NOT EXISTS`                                                       |
| 9  | `p11_session_memory.sql`     | 会话级长期记忆开关                                                | `chat_session` 增加 `memory_enabled TINYINT(1) NOT NULL DEFAULT 0`                                            | 查列后 `PREPARE/EXECUTE`                                                              |
| 10 | `p11_session_title.sql`      | 会话标题来源标记                                                 | `chat_session` 增加 `title_source VARCHAR(8) NOT NULL DEFAULT 'AUTO'`（`AFTER title`）                          | 查列后 `PREPARE/EXECUTE`                                                              |
| 11 | `p17_daily_quota.sql`        | 每日提问额度表 + 消息计次日期                                         | 新建 `user_daily_quota`；`chat_message` 增加 `quota_date DATE NULL`                                              | 建表 IF NOT EXISTS；查列后 `PREPARE/EXECUTE`                                             |
| 12 | `p18_document_delete.sql`    | 文档删除协议字段与超时扫描索引                                          | `doc_document` 增加 `delete_attempt_id`、`deleted_by`、`deleted_at`；增加 `idx_status_updated(status, updated_at)` | 查 `information_schema.columns/statistics` 后 `PREPARE/EXECUTE`                      |
| 13 | `p19_document_preview.sql`   | 扩容 MIME 字段以容纳 DOCX 标准 MIME（71 字符）                        | `doc_document.mime_type` 由 `VARCHAR(64)` 改为 `VARCHAR(128)`                                                  | 查 `character_maximum_length < 128` 后 `ALTER`                                       |

> 运行时由 `db-migrate.sh` 额外创建 `schema_migration` 表（不登记自身）。

### 2.3 最终结构叠加说明

按上表顺序叠加后，以下表为「建表 + 增量」共同结果，**新库与存量库最终结构一致**：

- `sys_user`：`p08_auth.sql` 建表时已含 `email`、`icon` 与可空 `password_hash`；`p08_email_avatar_alter.sql`、`p08_profile.sql` 只对存量库补齐，新库下条件跳过（`MODIFY COLUMN` 幂等重放）。
- `chat_session`：`p09_chat.sql` 建表 + `p11_session_title.sql`（`title_source`）+ `p11_session_memory.sql`（`memory_enabled`）。
- `chat_message`：`p09_chat.sql` 建表 + `p17_daily_quota.sql`（`quota_date`）。
- `doc_document`：`p05_document.sql` 建表 + `p18_document_delete.sql`（3 列 + 1 索引）+ `p19_document_preview.sql`（`mime_type` 64→128）。
- `doc_chunk_meta`、`chat_citation`、`banned_word`、`audit_log`、`sys_role`、`sys_user_role`、`email_verification_code`、`user_daily_quota`：仅单脚本定义，无后续增量。

### 2.4 与设计文档（02/03）的差异

> 以实际迁移脚本为准；下列差异供核对，不改变本文结构定义。

| 项                                              | 设计文档（`docs/02` / `docs/03`）                                                        | 实际实现（`db/*.sql` / 代码）                                                                                                     | 影响                                                  |
| ---------------------------------------------- | ---------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------- |
| `audit_log` 索引                                 | `03` §6 DDL：`idx_action_created`、`idx_user_created`、`idx_created(created_at DESC)` | `p08_audit.sql`：`idx_action_created`、`idx_user_created`、`idx_trace(trace_id)`，**没有 `idx_created`**                        | 按时间范围单独查日志可能走不到索引；文档 §6 索引说明中的 `idx_created` 与实际不一致 |
| `user_daily_quota` 表                           | `02` §6 / `03` §6 未列出                                                              | `p17_daily_quota.sql` 新建，联合主键 `(user_id, quota_date)`                                                                     | 设计文档缺表，实际已上线                                        |
| `chat_message.quota_date`                      | `02` §6.2.4 / `03` §6 未列出                                                          | `p17_daily_quota.sql` 增加 `quota_date DATE NULL`                                                                           | 同上                                                  |
| `schema_migration` 表                           | 未列出                                                                                | `scripts/db-migrate.sh` 创建                                                                                                | 运维元数据表，非业务模型                                        |
| `chat_session.title_source` / `memory_enabled` | `03` §6 已合并进建表 DDL，且 `memory_enabled` 带 COMMENT                                    | `p09` 建表 + `p11_session_title` / `p11_session_memory` 增量；`memory_enabled` 无 COMMENT                                       | 结构一致，仅注释与组织方式不同                                     |
| `doc_document` 删除字段与 `idx_status_updated`      | `03` §6 已合并进建表 DDL                                                                 | `p05` 建表 + `p18` 增量                                                                                                       | 结构一致                                                |
| `doc_document.mime_type` 长度                    | `03` §6 为 `VARCHAR(128)`                                                           | `p05` 初始 `VARCHAR(64)`，`p19` 扩至 `VARCHAR(128)`                                                                            | 最终一致                                                |
| `doc_document.status` 注释                       | `03` §6 注释含 `DELETE_FAILED/CLEANUP_FAILED`                                         | `p05` 注释未列这两个值；代码 `DocumentStatus` 枚举包含 10 个状态                                                                            | 列宽 `VARCHAR(24)` 足够，仅注释滞后                           |
| `audit_log.action` 取值                          | `p08_audit.sql` 注释列 `LOGIN/LOGIN_FAIL/DOC_UPLOAD/DOC_DELETE/BANNED_WORD_UPSERT`    | 代码常量实际为 `LOGIN`、`LOGIN_FAIL`、`PROFILE_UPDATE`、`CHAT_FINISH_FAIL`、`DOC_DELETE`（未检索到 `DOC_UPLOAD`/`BANNED_WORD_UPSERT` 写入点） | 注释与代码不完全一致，见 §5                                     |
| `audit_log.resource_type` 取值                   | 注释列 `DOCUMENT/USER/BANNED_WORD`                                                    | 代码还使用 `CHAT_MESSAGE`（`ChatService.java:387`）                                                                              | 注释滞后                                                |
| `banned_word.match_type`                       | `03` §6 注释 `EXACT/CONTAINS 正则待确认 Q-07`                                             | `p07` 注释「一期只支持 CONTAINS」；`BannedWordService` 写入仅接受 `CONTAINS`，读到其他值按 `CONTAINS` 处理并 WARN                                  | 语义以代码为准                                             |
| `sys_user.icon`                                | `02` §6.2.1 称 P08 已实现上传（本地/OSS）                                                    | `p08_auth.sql` 注释「一期只落库，上传后续接 OSS」；代码存在 `OssAvatarStorage`                                                                | 注释滞后，字段语义仍是 object key                              |
| 时区                                             | `02` §6.3 约定 `DATETIME(3)` 存 UTC                                                   | `application.yml` 默认 `serverTimezone=UTC`；生产 Compose 覆盖为 `serverTimezone=Asia/Shanghai`                                   | 部署连接串与设计约定存在差异，见 §5                                 |

---

## 3. 逐表结构明细

> 说明：可空性列直接使用 DDL 的 `NOT NULL` / `NULL`；默认值列 `—` 表示 DDL 未声明默认值（可空列默认 `NULL`，非空列无默认值）。字段说明优先引用 SQL `COMMENT` 原文，并补充代码中的取值约束。


### 3.1 用户与权限

#### 3.1.1 `sys_user`

- **用途**：用户账号主表，支撑用户名/密码登录与邮箱验证码登录、个人资料与头像、启用/禁用、最近登录时间。
- **定义来源**：`java-service/src/main/resources/db/p08_auth.sql:9-24`；存量库增量见 `p08_email_avatar_alter.sql`、`p08_profile.sql`
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `用户 FR-01`
- **实体 / Mapper**：`com.ncepu.rag.entity.SysUser`（`@TableName("sys_user")`） / `SysUserMapper`（MyBatis-Plus `BaseMapper`）
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：`uk_username (username)`、`uk_email (email)`
- **外键**：无（应用层逻辑引用）
- **索引**：

| 索引名 | 类型 | 字段（顺序/排序） | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `uk_username` | 唯一索引 | `username` | 登录名唯一 |
| `uk_email` | 唯一索引 | `email` | 邮箱唯一；MySQL 唯一索引允许多个 `NULL`，用户名账号可不填邮箱 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 主键 |
| `username` | `VARCHAR(64)` | NOT NULL | — | 登录名 FR-01；邮箱用户取邮箱 |
| `email` | `VARCHAR(128)` | NULL | — | 邮箱；验证码登录唯一键（`uk_email`） |
| `password_hash` | `VARCHAR(100)` | NULL | — | BCrypt 哈希；邮箱登录用户为 NULL（`p08_email_avatar_alter.sql` 将其改为可空） |
| `display_name` | `VARCHAR(64)` | NULL | — | 展示名，默认等于 `username` |
| `icon` | `VARCHAR(255)` | NULL | — | 头像 object key（非 URL）；SQL 注释「一期只落库，上传后续接 OSS」，02 §6.2.1 称 P08 已实现上传（本地/OSS） |
| `status` | `TINYINT` | NOT NULL | `1` | 1 启用 0 禁用 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |
| `updated_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)` | 更新时间 |
| `last_login_at` | `DATETIME(3)` | NULL | — | 最近登录 FR-40 |

- **表间关系**：被 `sys_user_role.user_id`、`chat_session.user_id`、`chat_message.user_id`、`doc_document.uploader_id`、`doc_document.deleted_by`、`banned_word.created_by`、`audit_log.user_id`、`user_daily_quota.user_id` 逻辑引用；`email` 与 `email_verification_code.email` 按邮箱逻辑关联（非外键）。
- **备注**：`p08_auth.sql` 建表即含 `email`、`icon`、可空 `password_hash`；两个增量脚本仅服务存量库，通过查询 `information_schema` 保证幂等。

#### 3.1.2 `sys_role`

- **用途**：角色字典表；`p08_auth.sql` 通过 `INSERT IGNORE` 初始化 3 个角色（`STUDENT` 学生、`ADMIN` 管理员、`REVIEWER` 审核员）。
- **定义来源**：`p08_auth.sql:27-36`（种子数据 `p08_auth.sql:48-52`）
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `角色 FR-02`
- **实体 / Mapper**：`com.ncepu.rag.entity.SysRole` / `SysRoleMapper`
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：`uk_code (code)`
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段 | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `uk_code` | 唯一索引 | `code` | 角色码唯一；种子数据幂等依赖此键 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 主键 |
| `code` | `VARCHAR(32)` | NOT NULL | — | `STUDENT`/`ADMIN`/`REVIEWER` FR-02 |
| `name` | `VARCHAR(64)` | NOT NULL | — | 角色名 |
| `description` | `VARCHAR(255)` | NULL | — | 描述 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |

- **表间关系**：被 `sys_user_role.role_id` 逻辑引用。
- **备注**：`REVIEWER` 一期仅建码不赋权（`docs/02-总体设计.md` §6.2.2）；「教师」角色不存在（Q-05 已关闭）。

#### 3.1.3 `sys_user_role`

- **用途**：用户与角色的多对多关联表。
- **定义来源**：`p08_auth.sql:39-45`
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `用户角色关联 FR-02`
- **实体 / Mapper**：`com.ncepu.rag.entity.SysUserRole` / `SysUserRoleMapper`（未继承 `BaseMapper`，使用注解 SQL：`selectRoleCodesByUserId`、`insertRelation`（`INSERT IGNORE`）、`deleteByUserId`、`deleteRelation`）
- **主键**：复合主键 `(user_id, role_id)`
- **唯一约束**：由主键保证 `(user_id, role_id)` 唯一
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段 | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键（联合） | `(user_id, role_id)` | 按用户查角色；同时防止重复授权 |
| `idx_role` | 普通索引 | `role_id` | 按角色反查用户 / 角色维度统计 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `user_id` | `BIGINT UNSIGNED` | NOT NULL | — | 用户 FR-02 |
| `role_id` | `BIGINT UNSIGNED` | NOT NULL | — | 角色 FR-02 |

- **表间关系**：`user_id` → `sys_user.id`；`role_id` → `sys_role.id`。
- **备注**：无 `created_at` 等审计字段；联合主键不使用 MyBatis-Plus 单主键 CRUD。

#### 3.1.4 `email_verification_code`

- **用途**：邮箱登录验证码记录；只存 SHA-256 哈希，不存明文；一次性使用、带过期时间与尝试次数限制。
- **定义来源**：`p08_email_avatar.sql:7-19`
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `邮箱验证码`
- **实体 / Mapper**：`com.ncepu.rag.entity.EmailVerificationCode` / `EmailVerificationCodeMapper`
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：无（除主键）
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段（顺序/排序） | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `idx_email_created` | 普通索引 | `(email, created_at DESC)` | 按邮箱查最近发送记录（冷却与频次限制） |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 主键 |
| `email` | `VARCHAR(128)` | NOT NULL | — | 目标邮箱（`docs/02` 说明：统一 trim + 小写） |
| `code_hash` | `CHAR(64)` | NOT NULL | — | `SHA-256(验证码)`，不存明文（`docs/02` §6.2.10 说明为 `SHA-256(email + ":" + code)`） |
| `purpose` | `VARCHAR(16)` | NOT NULL | `'LOGIN'` | 用途；一期固定 `LOGIN`（`EmailCodeService.PURPOSE_LOGIN`） |
| `attempts` | `TINYINT` | NOT NULL | `0` | 已尝试验证次数；达到 `auth.email.max-attempts`（默认 5）后作废 |
| `used` | `TINYINT` | NOT NULL | `0` | 1 已使用（一次性） |
| `expires_at` | `DATETIME(3)` | NOT NULL | — | 过期时间 |
| `ip` | `VARCHAR(45)` | NULL | — | 请求方 IP（支持 IPv6） |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |

- **表间关系**：按 `email` 与 `sys_user.email` 逻辑对应，**无外键**（允许未注册邮箱先收码，发送时防枚举）。
- **备注**：验证通过立即 `used=1`；超过尝试阈值该码作废（`EmailCodeService`）。


### 3.2 文档与知识库

#### 3.2.1 `doc_document`

- **用途**：文档元数据主表，记录上传文件信息、入库状态机、分块计数与删除协议字段；主键为业务 UUID（跨 gRPC、Qdrant payload、原文目录透传）。
- **定义来源**：`p05_document.sql:17-38` + `p18_document_delete.sql`（`delete_attempt_id`、`deleted_by`、`deleted_at`、`idx_status_updated`）+ `p19_document_preview.sql`（`mime_type` 扩至 128）
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `文档元数据 FR-10`
- **实体 / Mapper**：`com.ncepu.rag.entity.DocDocument`（`@TableId(value = "id", type = IdType.INPUT)`） / `DocDocumentMapper`
- **主键**：`id`（`VARCHAR(36)`，UUID 即 `document_id`）
- **唯一约束**：无（除主键）
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段（顺序/排序） | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键（UUID） |
| `idx_status_created` | 普通索引 | `(status, created_at DESC)` | 管理后台按状态筛选 + 上传时间倒序 |
| `idx_status_updated` | 普通索引 | `(status, updated_at)` | P18 新增；删除超时扫描（`status='DELETING'` 且 `updated_at < NOW(3) - INTERVAL`） |
| `idx_uploader` | 普通索引 | `(uploader_id)` | 按上传管理员查询 |
| `idx_sha256` | 普通索引 | `(sha256)` | 按整文件摘要查重/校验 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `VARCHAR(36)` | NOT NULL | — | UUID 即 `document_id` FR-06 FR-11 |
| `file_name` | `VARCHAR(255)` | NOT NULL | — | 原始文件名 FR-10 |
| `title` | `VARCHAR(255)` | NULL | — | 文档标题 FR-09 |
| `version` | `VARCHAR(32)` | NOT NULL | `'v1'` | 版本；语义见 Q-12 |
| `source` | `VARCHAR(255)` | NULL | — | 来源说明 FR-09 |
| `permission` | `VARCHAR(32)` | NOT NULL | `'ALL'` | 一期仅占位不参与过滤 UD-07 |
| `mime_type` | `VARCHAR(128)` | NULL | — | 原始文件标准 MIME（`p05` 初始 `VARCHAR(64)`，`p19` 扩至 128 以容纳 DOCX 的 71 字符 MIME） |
| `size_bytes` | `BIGINT UNSIGNED` | NOT NULL | `0` | 字节数 FR-07 |
| `sha256` | `CHAR(64)` | NULL | — | 整文件摘要 FR-07 |
| `status` | `VARCHAR(24)` | NOT NULL | `'PENDING'` | 状态机。SQL 注释列 `PENDING/UPLOADING/PROCESSING/SUCCESS/FAILED/DELETING/DELETED/UNSUPPORTED`；代码 `DocumentStatus` 还包含 `DELETE_FAILED`、`CLEANUP_FAILED`（共 10 个值） |
| `error_message` | `VARCHAR(512)` | NULL | — | 失败原因 FR-10 |
| `chunk_count` | `INT` | NULL | — | 分块数 FR-15 |
| `uploader_id` | `BIGINT UNSIGNED` | NOT NULL | — | 上传管理员 FR-40 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 上传时间 FR-10 |
| `updated_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)` | 更新时间；与 `status` 组成 `idx_status_updated` |
| `delete_attempt_id` | `VARCHAR(36)` | NULL | — | 最近一次删除操作 ID（P18），防止迟到结果覆盖新状态 |
| `deleted_by` | `BIGINT UNSIGNED` | NULL | — | 最近发起删除的管理员（P18） |
| `deleted_at` | `DATETIME(3)` | NULL | — | 删除完成时间（P18） |

- **表间关系**：`uploader_id`、`deleted_by` → `sys_user.id`；被 `doc_chunk_meta.doc_id`（N:1，删除成功时清理）、`chat_citation.doc_id`（N:1 弱引用，历史快照保留）引用。
- **备注**：
  - 删除为状态机逻辑删除：`SUCCESS → DELETING → DELETED` 或 `DELETE_FAILED`，保留行；删除成功事务内 `chunk_count=0`、`deleted_at=NOW(3)`，并删除 `doc_chunk_meta` 行（`DocumentDeletionService.java:85-94`）。
  - `status` 合法迁移由 `DocumentStatus` 白名单强制，不在白名单内抛 `IllegalStateException`。
  - 状态机：`PENDING→UPLOADING→PROCESSING→SUCCESS`，`UPLOADING/PROCESSING→FAILED/CLEANUP_FAILED`，`FAILED→UPLOADING`（重试），`SUCCESS→DELETING`，`DELETING→DELETED/DELETE_FAILED`，`CLEANUP_FAILED/DELETE_FAILED→DELETING`，`PENDING→UNSUPPORTED`。

#### 3.2.2 `doc_chunk_meta`

- **用途**：分块清单表；一行对应一个文本块，只存定位信息（章节、条款、块序号、Qdrant 点 ID、Token 数），**不存正文**（正文在 Qdrant payload 的 `text` 字段）。用于管理后台分块预览（R-12）与溯源证据链。
- **定义来源**：`p05_document.sql:46-58`
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `分块清单：Python 经 IngestResult.chunks 回传，Java 批量写入`
- **实体 / Mapper**：`com.ncepu.rag.entity.DocChunkMeta` / `DocChunkMetaMapper`（自定义 `selectByDocIdOrderByChunkIndex`、`deleteByDocId`、`upsertBatch`）
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：`uk_doc_chunk (doc_id, chunk_index)`
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段 | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `uk_doc_chunk` | 唯一索引 | `(doc_id, chunk_index)` | 同一文档内块序号唯一；`upsertBatch` 的 `ON DUPLICATE KEY UPDATE` 依赖此键 |
| `idx_doc` | 普通索引 | `(doc_id)` | 按文档查询/删除；**与 `uk_doc_chunk` 最左前缀 `(doc_id)` 重复，属冗余索引**（脚本原样定义） |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 主键 |
| `doc_id` | `VARCHAR(36)` | NOT NULL | — | 所属文档 FR-09 |
| `chunk_index` | `INT` | NOT NULL | — | 块序号 FR-15 |
| `section_path` | `VARCHAR(512)` | NULL | — | 章节路径 FR-09 |
| `clause` | `VARCHAR(128)` | NULL | — | 条款编号（见 `docs/00` §6.4 D-04） |
| `qdrant_point_id` | `VARCHAR(64)` | NULL | — | 向量点 ID（对应 Qdrant point） |
| `token_count` | `INT` | NULL | — | Token 数 FR-15 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |

- **表间关系**：`doc_id` → `doc_document.id`；`qdrant_point_id` → Qdrant point（外部存储，逻辑对应）。
- **备注**：
  - 一致性约束：本表行数 == `doc_document.chunk_count` == Qdrant 中该 `doc_id` 的点数。
  - 写入方式：`DocumentService` 在入库成功事务内先 `deleteByDocId`，再 `upsertBatch`（`ON DUPLICATE KEY UPDATE` 作为第二道保险）。
  - 删除文档成功时 `DocumentDeletionService` 在同一事务内调用 `deleteByDocId(id)`。


### 3.3 问答会话

#### 3.3.1 `chat_session`

- **用途**：问答会话表；记录归属用户、标题及来源、会话级模型选择、长期记忆开关、逻辑删除标记与最近活跃时间。
- **定义来源**：`p09_chat.sql:7-17` + `p11_session_title.sql`（`title_source`）+ `p11_session_memory.sql`（`memory_enabled`）
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `问答会话 FR-35`
- **实体 / Mapper**：`com.ncepu.rag.entity.ChatSession` / `ChatSessionMapper`
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：无（除主键）
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段（顺序/排序） | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键；对外以字符串形式透传（`ChatRequest.session_id`） |
| `idx_user_updated` | 普通索引 | `(user_id, deleted, updated_at DESC)` | 会话列表：按用户 + 未删除 + 最近活跃倒序 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 会话ID，作为 `ChatRequest.session_id` 的字符串形态 |
| `user_id` | `BIGINT UNSIGNED` | NOT NULL | — | 归属用户 FR-35 FR-37 |
| `title` | `VARCHAR(128)` | NULL | — | 会话标题，取首问截断（首问前 50 个码点，P11 后异步生成更短标题） |
| `title_source` | `VARCHAR(8)` | NOT NULL | `'AUTO'` | `AUTO`=自动生成 / `USER`=用户手改；`USER` 后不再自动更新标题（`p11_session_title.sql`，`AFTER title`） |
| `model_id` | `VARCHAR(64)` | NULL | — | 会话级模型选择，内部 id；空=服务端默认 |
| `deleted` | `TINYINT` | NOT NULL | `0` | 逻辑删除 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |
| `updated_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)` | 最近活跃 FR-37 |
| `memory_enabled` | `TINYINT(1)` | NOT NULL | `0` | 会话级长期记忆开关，默认关闭（`p11_session_memory.sql` 追加在表末尾，SQL 未带 COMMENT） |

- **表间关系**：`user_id` → `sys_user.id`；被 `chat_message.session_id` 引用。
- **备注**：会话删除为 `deleted=1` 逻辑删除；`model_id` 为空时使用服务端默认模型（模型白名单在 Python 侧 `config/models.yaml`）。

#### 3.3.2 `chat_message`

- **用途**：问答消息表；一次问答写两行：`USER`（问题，插入即 OK）与 `ASSISTANT`（先 PENDING，流结束后改 OK/REFUSED/ERROR）。
- **定义来源**：`p09_chat.sql:19-36` + `p17_daily_quota.sql`（`quota_date`）
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `问答消息 FR-36`
- **实体 / Mapper**：`com.ncepu.rag.entity.ChatMessage` / `ChatMessageMapper`
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：`uk_trace_role (trace_id, role)` —— 幂等键：同 trace 同角色仅一条
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段 | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `uk_trace_role` | 唯一索引 | `(trace_id, role)` | 幂等：同 trace 同角色仅一条；并发同 trace 由数据库唯一键兜底（服务层捕获 `DuplicateKeyException` 后重查） |
| `idx_session_created` | 普通索引 | `(session_id, created_at)` | 会话消息列表（按时间） |
| `idx_user_created` | 普通索引 | `(user_id, created_at)` | 按用户查消息/日志 |
| `idx_status_created` | 普通索引 | `(status, created_at)` | 状态筛选（如管理后台拒答筛选、僵尸 PENDING 清理） |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 消息ID |
| `session_id` | `BIGINT UNSIGNED` | NOT NULL | — | 所属会话 FR-35 FR-36 |
| `user_id` | `BIGINT UNSIGNED` | NOT NULL | — | 提问用户 FR-37 FR-39 |
| `role` | `VARCHAR(16)` | NOT NULL | — | `USER` / `ASSISTANT`（`ChatRole` 枚举） |
| `content` | `MEDIUMTEXT` | NULL | — | 正文；拒答时为统一引导语 FR-36 |
| `status` | `VARCHAR(16)` | NOT NULL | `'PENDING'` | `PENDING`/`OK`/`REFUSED`/`ERROR` FR-29 FR-39 |
| `refusal_reason` | `VARCHAR(32)` | NULL | — | `OUT_OF_DOMAIN`/`QUESTION_BANNED`/`ANSWER_BANNED`；`NO_CONTEXT` 一期不产生 |
| `model_id` | `VARCHAR(64)` | NULL | — | 本条答案实际使用的模型 id（空=服务端默认） |
| `trace_id` | `VARCHAR(64)` | NULL | — | 请求追踪，与 `x-request-id` 同值 |
| `latency_ms` | `INT` | NULL | — | 生成耗时 ms，仅记录不设阈值 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 时间 FR-39 |
| `quota_date` | `DATE` | NULL | — | 仅已计次的 `ASSISTANT` 有值，退回后清空（`p17_daily_quota.sql`） |

- **表间关系**：`session_id` → `chat_session.id`；`user_id` → `sys_user.id`；`(user_id, quota_date)` → `user_daily_quota.(user_id, quota_date)`（可空，仅计次消息）；被 `chat_citation.message_id` 引用。
- **备注**：
  - `uk_trace_role` 中 `trace_id` 允许 `NULL`；按 MySQL 唯一索引语义，多个 `NULL` 不冲突，即 `trace_id` 为空的行不受该幂等键约束。
  - `refusal_reason` 存**去前缀**的值（如 `OUT_OF_DOMAIN`），与 SSE 契约一致。
  - 启动时 `ChatPendingSweeper` 会把遗留 `PENDING` 行置 `ERROR`（数据库不可用只留 WARN）。

#### 3.3.3 `chat_citation`

- **用途**：答案引用来源表；保存每条答案的引用快照（文档标题、章节路径、条款、版本、摘要、排序、相似度），用于消息回显与溯源。
- **定义来源**：`p09_chat.sql:38-55`
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `引用来源 FR-26`
- **实体 / Mapper**：`com.ncepu.rag.entity.ChatCitation` / `ChatCitationMapper`
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：无（除主键）
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段 | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `idx_message_rank` | 普通索引 | `(message_id, rank_no)` | 一次渲染一条消息的全部引用并按 `rank_no` 排序 |
| `idx_doc` | 普通索引 | `(doc_id)` | 按来源文档反查引用 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 主键 |
| `message_id` | `BIGINT UNSIGNED` | NOT NULL | — | 所属答案消息 FR-26 |
| `doc_id` | `VARCHAR(36)` | NOT NULL | — | 来源文档 FR-26 |
| `title` | `VARCHAR(255)` | NULL | — | 文档标题/文件名 |
| `section_path` | `VARCHAR(512)` | NULL | — | 章节路径 FR-09 FR-26 |
| `clause` | `VARCHAR(128)` | NULL | — | 条款编号 |
| `source` | `VARCHAR(255)` | NULL | — | 来源说明 FR-09 |
| `version` | `VARCHAR(32)` | NULL | — | 文档版本 FR-09 |
| `chunk_index` | `INT` | NULL | — | 分块序号 FR-09 |
| `score` | `DECIMAL(6,4)` | NULL | — | 相似度，一期仅记录（为二期 Reranker 留痕） |
| `rank_no` | `INT` | NOT NULL | — | 展示顺序 FR-27 |
| `snippet` | `VARCHAR(512)` | NULL | — | 命中摘要 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |

- **表间关系**：`message_id` → `chat_message.id`；`doc_id` → `doc_document.id`（弱引用/历史快照）。
- **备注**：只在 `chat_message.status = OK` 时写入，拒答不写引用；`rank_no` 来自 Python 的 `Citation.rank`。文档删除不清理本表引用记录（`DocumentDeletionService` 只删 `doc_chunk_meta`）。

### 3.4 配额

#### 3.4.1 `user_daily_quota`

- **用途**：用户每日提问次数计数表；按「用户 + 业务自然日」一行，`used_count` 含已受理的在途提问；由联合主键串行化并发扣减，不依赖 Redis 或午夜清表。
- **定义来源**：`p17_daily_quota.sql:2-9`
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`（未显式 COLLATE），表注释 `用户每日提问次数`
- **实体 / Mapper**：**无实体类**；`com.ncepu.rag.mapper.DailyQuotaMapper` 使用注解 SQL 直接访问（`used`、`ensureDay`、`reserve`、`refund`）
- **主键**：复合主键 `(user_id, quota_date)`
- **唯一约束**：由主键保证
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段 | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键（联合） | `(user_id, quota_date)` | 并发首问由联合主键串行化；按用户+日期读写 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `user_id` | `BIGINT UNSIGNED` | NOT NULL | — | 用户 ID |
| `quota_date` | `DATE` | NOT NULL | — | 提问时所在的业务自然日 |
| `used_count` | `INT UNSIGNED` | NOT NULL | `0` | 已用次数（含已受理的在途提问） |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |
| `updated_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)` | 更新时间 |

- **表间关系**：`user_id` → `sys_user.id`；被 `chat_message.(user_id, quota_date)` 关联（`DailyQuotaMapper.refund` 通过 `JOIN user_daily_quota q ON q.user_id = m.user_id AND q.quota_date = m.quota_date` 回退）。
- **备注**：
  - `ensureDay`：`INSERT INTO user_daily_quota (user_id, quota_date) VALUES (?, ?) ON DUPLICATE KEY UPDATE used_count = used_count`（不依赖 upsert 行数区分首次写入）。
  - `reserve`：`UPDATE ... SET used_count = used_count + 1 WHERE user_id = ? AND quota_date = ? AND used_count < ?`；影响 1 行表示成功，0 行表示额度已满。
  - `refund`：仅由赢得 `PENDING → ERROR` 的事务调用，按消息上的原 `quota_date` 退回，并清空 `chat_message.quota_date`。
  - 不回填历史消息；关闭额度开关时迁移仍须执行（`docs/P17-实现说明.md`）。


### 3.5 内容安全与审计

#### 3.5.1 `banned_word`

- **用途**：违禁词表；Java 独占读写，问答时由 `BannedWordService.enabledSnapshot()` 读出启用词条随 `ChatRequest.banned_words` 传给 Python；唯一键 `(word, scope)` 允许同一个词在 `QUESTION`/`ANSWER` 两个 scope 下分别存在并各自启停。
- **定义来源**：`p07_banned_word.sql:15-27`
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `违禁词表 FR-33`
- **实体 / Mapper**：`com.ncepu.rag.entity.BannedWord` / `BannedWordMapper`
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：`uk_word_scope (word, scope)`
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段 | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `uk_word_scope` | 唯一索引 | `(word, scope)` | 同词可在不同 scope 各存一条；防止同 scope 重复 |
| `idx_enabled` | 普通索引 | `(enabled)` | 查询启用词条快照 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 主键 |
| `word` | `VARCHAR(128)` | NOT NULL | — | 词条 FR-31 FR-33 |
| `scope` | `VARCHAR(16)` | NOT NULL | `'BOTH'` | `QUESTION`/`ANSWER`/`BOTH` FR-31（`BannedWordService` 校验） |
| `match_type` | `VARCHAR(16)` | NOT NULL | `'CONTAINS'` | 一期只支持 `CONTAINS`（写入校验；读到非 CONTAINS 按 CONTAINS 处理并 WARN） |
| `enabled` | `TINYINT` | NOT NULL | `1` | 是否启用 FR-33 |
| `created_by` | `BIGINT UNSIGNED` | NULL | — | 创建管理员 FR-40 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |
| `updated_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)` | 更新时间 |

- **表间关系**：`created_by` → `sys_user.id`（可空）。
- **备注**：不塞种子数据，词条由管理后台创建；`word` 单列不唯一。

#### 3.5.2 `audit_log`

- **用途**：审计日志表；记录登录、资料修改、文档删除、问答收尾失败等操作；`detail` 为已脱敏 JSON（禁止密码、Token、验证码）。异步批量写库（队列满即丢弃并计数，不阻塞业务）。
- **定义来源**：`p08_audit.sql:12-28`
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`，`COLLATE=utf8mb4_0900_ai_ci`，表注释 `审计日志 FR-40`
- **实体 / Mapper**：`com.ncepu.rag.entity.AuditLog` / `AuditLogMapper`
- **主键**：`id`（`BIGINT UNSIGNED NOT NULL AUTO_INCREMENT`）
- **唯一约束**：无（除主键）
- **外键**：无（操作人可空；登录失败时还没有 `user_id`）
- **索引**：

| 索引名 | 类型 | 字段（顺序/排序） | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `idx_action_created` | 普通索引 | `(action, created_at DESC)` | 按动作 + 时间倒序查后台列表 |
| `idx_user_created` | 普通索引 | `(user_id, created_at DESC)` | 按人查历史 |
| `idx_trace` | 普通索引 | `(trace_id)` | 按 trace 反查（与 `chat_message.trace_id` 对账） |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `id` | `BIGINT UNSIGNED` | NOT NULL | `AUTO_INCREMENT` | 主键 |
| `user_id` | `BIGINT UNSIGNED` | NULL | — | 操作人；系统动作/登录失败可空 FR-40 |
| `action` | `VARCHAR(64)` | NOT NULL | — | SQL 注释：`LOGIN`/`LOGIN_FAIL`/`DOC_UPLOAD`/`DOC_DELETE`/`BANNED_WORD_UPSERT`；代码常量：`LOGIN`、`LOGIN_FAIL`、`PROFILE_UPDATE`、`CHAT_FINISH_FAIL`、`DOC_DELETE`（见 §5） |
| `resource_type` | `VARCHAR(32)` | NULL | — | SQL 注释：`DOCUMENT`/`USER`/`BANNED_WORD`；代码还写 `CHAT_MESSAGE` |
| `resource_id` | `VARCHAR(64)` | NULL | — | 资源标识（多态） |
| `detail` | `JSON` | NULL | — | 附加信息，必须已脱敏 NFR-12 |
| `ip` | `VARCHAR(45)` | NULL | — | 支持 IPv6 |
| `user_agent` | `VARCHAR(255)` | NULL | — | 客户端标识 |
| `result` | `VARCHAR(16)` | NOT NULL | — | `SUCCESS`/`FAIL` |
| `trace_id` | `VARCHAR(64)` | NULL | — | 全链路追踪号 |
| `created_at` | `DATETIME(3)` | NOT NULL | `CURRENT_TIMESTAMP(3)` | 创建时间 |

- **表间关系**：`user_id` → `sys_user.id`（可空）；`trace_id` 与 `chat_message.trace_id` 逻辑对账；`resource_id` 为多态弱引用。
- **备注**：SQL 注释中的 `DOC_UPLOAD`、`BANNED_WORD_UPSERT` 在 Java 代码中未检索到写入点；代码实际写入的 `PROFILE_UPDATE`、`CHAT_FINISH_FAIL` 不在 SQL 注释中。`docs/03` §6 草案中的 `idx_created` 未在脚本中创建，实际为 `idx_trace`。

### 3.6 迁移工具表

#### 3.6.1 `schema_migration`

- **用途**：迁移执行登记表；记录每个已执行的 `db/*.sql` 文件名，重复执行时跳过已登记脚本；`--baseline` / 自动基线用于把 `p0[0-9]_*.sql` 登记为已执行（不执行 SQL）。
- **定义来源**：`scripts/db-migrate.sh:79-82`（运行时 `CREATE TABLE IF NOT EXISTS`，**不在任何 `.sql` 迁移文件中**）
- **表属性**：`ENGINE=InnoDB`，`DEFAULT CHARSET=utf8mb4`（未显式 COLLATE），无表注释
- **主键**：`filename`
- **唯一约束**：由主键保证
- **外键**：无
- **索引**：

| 索引名 | 类型 | 字段 | 说明 / 用途 |
|---|---|---|---|
| `PRIMARY` | 主键 | `filename` | 按文件名登记/查询 |

- **字段**：

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `filename` | `VARCHAR(255)` | NOT NULL | — | 迁移文件名（如 `p19_document_preview.sql`） |
| `applied_at` | `TIMESTAMP` | NOT NULL | `CURRENT_TIMESTAMP` | 登记时间 |

- **表间关系**：无（独立运维元数据表）。
- **备注**：`schema_migration` 自身不登记；若某文件已登记但内容有更新，需手工删除对应记录后重跑（`docs/ops/部署排错手册.md`）。

---

## 4. 索引汇总

> 共 36 个索引定义（含 13 个主键）。`DESC` 表示降序索引列（MySQL 8 支持）。

| 表 | 索引名 | 类型 | 字段（顺序/排序） | 用途 |
|---|---|---|---|---|
| `sys_user` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `sys_user` | `uk_username` | 唯一 | `username` | 登录名唯一 |
| `sys_user` | `uk_email` | 唯一 | `email` | 邮箱唯一（允许多个 NULL） |
| `sys_role` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `sys_role` | `uk_code` | 唯一 | `code` | 角色码唯一 |
| `sys_user_role` | `PRIMARY` | 主键（联合） | `(user_id, role_id)` | 用户-角色唯一 + 按用户查 |
| `sys_user_role` | `idx_role` | 普通 | `role_id` | 按角色反查 |
| `email_verification_code` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `email_verification_code` | `idx_email_created` | 普通 | `(email, created_at DESC)` | 按邮箱查最近验证码 |
| `chat_session` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `chat_session` | `idx_user_updated` | 普通 | `(user_id, deleted, updated_at DESC)` | 会话列表（未删除 + 最近活跃倒序） |
| `chat_message` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `chat_message` | `uk_trace_role` | 唯一 | `(trace_id, role)` | 同 trace 同角色幂等 |
| `chat_message` | `idx_session_created` | 普通 | `(session_id, created_at)` | 会话消息列表 |
| `chat_message` | `idx_user_created` | 普通 | `(user_id, created_at)` | 按用户查消息 |
| `chat_message` | `idx_status_created` | 普通 | `(status, created_at)` | 按状态筛选/清理 |
| `chat_citation` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `chat_citation` | `idx_message_rank` | 普通 | `(message_id, rank_no)` | 消息引用按展示顺序读取 |
| `chat_citation` | `idx_doc` | 普通 | `(doc_id)` | 按文档反查引用 |
| `doc_document` | `PRIMARY` | 主键 | `id` | 聚簇主键（UUID） |
| `doc_document` | `idx_status_created` | 普通 | `(status, created_at DESC)` | 后台按状态筛选 + 时间倒序 |
| `doc_document` | `idx_status_updated` | 普通 | `(status, updated_at)` | 删除超时扫描（P18） |
| `doc_document` | `idx_uploader` | 普通 | `(uploader_id)` | 按上传管理员查 |
| `doc_document` | `idx_sha256` | 普通 | `(sha256)` | 按摘要查重 |
| `doc_chunk_meta` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `doc_chunk_meta` | `uk_doc_chunk` | 唯一 | `(doc_id, chunk_index)` | 块序号唯一 + upsert 冲突键 |
| `doc_chunk_meta` | `idx_doc` | 普通 | `(doc_id)` | 按文档查询/删除（与 `uk_doc_chunk` 前缀冗余） |
| `audit_log` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `audit_log` | `idx_action_created` | 普通 | `(action, created_at DESC)` | 按动作 + 时间倒序查列表 |
| `audit_log` | `idx_user_created` | 普通 | `(user_id, created_at DESC)` | 按操作人查历史 |
| `audit_log` | `idx_trace` | 普通 | `(trace_id)` | 按 trace 反查 |
| `banned_word` | `PRIMARY` | 主键 | `id` | 聚簇主键 |
| `banned_word` | `uk_word_scope` | 唯一 | `(word, scope)` | 同词不同 scope 分别唯一 |
| `banned_word` | `idx_enabled` | 普通 | `(enabled)` | 启用词条快照 |
| `user_daily_quota` | `PRIMARY` | 主键（联合） | `(user_id, quota_date)` | 用户每日一行 + 并发串行化 |
| `schema_migration` | `PRIMARY` | 主键 | `filename` | 迁移登记查询 |

---

## 5. 不确定点与待确认事项

| 编号 | 事项 | 说明 / 建议 |
|---|---|---|
| U-1 | **未直连数据库核对** | 本文最终结构由 13 个迁移脚本按文件名顺序叠加推导，未对运行中的 MySQL 执行 `SHOW CREATE TABLE`。若生产库存在手工改表或跳过的迁移，可能不一致。可用 `bash scripts/db-migrate.sh --local` 后逐表 `SHOW CREATE TABLE` 核对。 |
| U-2 | **`audit_log.action` 注释与代码不一致** | SQL 注释列 `DOC_UPLOAD`、`BANNED_WORD_UPSERT`，但 Java 代码中未检索到这两个动作的写入点；代码实际写入 `PROFILE_UPDATE`、`CHAT_FINISH_FAIL` 未在注释中列出。是否为历史规划值待确认。 |
| U-3 | **`audit_log.resource_type` 注释不全** | 注释仅列 `DOCUMENT`/`USER`/`BANNED_WORD`，代码还使用 `CHAT_MESSAGE`（`ChatService.java:387`）。 |
| U-4 | **时区配置不一致** | `docs/02` §6.3 约定 `DATETIME(3)` 存 UTC；`application.yml:65` 默认 `serverTimezone=UTC`，但生产 `deploy/multi-host/java/docker-compose.yml:36` 设置 `serverTimezone=Asia/Shanghai`。JDBC 驱动的时区换算行为随部署环境不同，需确认生产实际写入语义是否与约定一致。 |
| U-5 | **`user_daily_quota` 无实体类** | 仅存在 `DailyQuotaMapper` 注解 SQL，无对应 `entity` 类；若后续使用 MyBatis-Plus 通用 CRUD 需补实体。 |
| U-6 | **`schema_migration` 无迁移文件** | 仅在 `scripts/db-migrate.sh` 中 `CREATE TABLE IF NOT EXISTS`，不登记自身；不在 codebase-memory-mcp 的 `Table` 节点中（其只索引了 12 张业务表）。 |
| U-7 | **`doc_chunk_meta.idx_doc` 冗余** | `idx_doc (doc_id)` 是 `uk_doc_chunk (doc_id, chunk_index)` 的最左前缀，按索引最左前缀原则冗余；脚本原样保留，未做清理迁移。 |
| U-8 | **`chat_message.uk_trace_role` 对 NULL 的语义** | `trace_id` 可空，MySQL 唯一索引允许多个 `NULL`；`trace_id` 为空的消息不受该幂等键约束。 |
| U-9 | **`doc_document.status` 注释滞后** | SQL 注释未列 `DELETE_FAILED`、`CLEANUP_FAILED`，代码 `DocumentStatus` 枚举包含（列宽 24 足够）。 |
| U-10 | **`sys_user.icon` 注释与实现进度表述不一致** | SQL 注释「一期只落库，上传后续接 OSS」；`docs/02` §6.2.1 称 P08 已实现上传（本地/OSS），代码存在 `OssAvatarStorage`。字段语义（object key）无歧义。 |
| U-11 | **Qdrant 不在 MySQL 内** | 向量与正文 payload 存于外部 Qdrant collection `campus_policy_chunks`（见 §6.1），`doc_chunk_meta.qdrant_point_id` 仅逻辑对应，跨存储一致性由入库/删除流程与测试保证。 |
| U-12 | **`chat_citation.doc_id` 弱引用** | 文档删除后引用行保留（历史快照），不会级联删除；若需要「引用指向已删文档」的展示策略，需业务层处理。 |

---

## 6. 附录

### 6.1 Qdrant 向量存储（非 MySQL）

> 来源：`docs/02-总体设计.md` §6.4、`docs/03-详细设计技术方案.md` §7、`python-rag/app/store/qdrant_store.py`、`python-rag/tests/test_ingest_rpc.py`。Qdrant 不是关系表，不纳入 §3 逐表说明，但与 `doc_document`/`doc_chunk_meta` 存在数据对应关系。

| 项 | 值 | 说明 |
|---|---|---|
| Collection | `campus_policy_chunks` | 单 collection；多 skill 复用同一 collection 时以 `skill` 字段隔离 |
| 向量距离 | `Cosine` | 维度由 `EmbeddingProvider.dim` 运行时提供（设计文档 Q-02 待确认项） |
| payload 索引 | `doc_id`、`section_path`、`skill`、`clause`（keyword） | 设计文档 §7.1 |
| payload 字段 | `doc_id`、`title`、`section_path`、`clause`、`version`、`source`、`permission`、`chunk_index`、`text`、`token_count`、`skill`、`updated_at` | 正文 `text` 在 payload 中，`doc_chunk_meta` 不存正文 |
| 点 ID | `QdrantStore.point_id_for(doc_id, version, chunk_index)` = `uuid5(NAMESPACE_URL, "{doc_id}:{version}:{chunk_index}")` 生成的确定性 UUID，回传为 `doc_chunk_meta.qdrant_point_id` | 与 `IngestResult.chunks` 一致，重复入库幂等 |
| 删除 | Python 按 `doc_id` 过滤删除该文档全部点（P18 删除协议） | 与 `doc_document` 状态机、`doc_chunk_meta` 清理联动 |
| 访问边界 | 仅 Python RAG 访问 Qdrant；Java 通过 gRPC 间接读写 | `python-rag/requirements.txt` 仅 `qdrant-client`，无 MySQL 驱动 |


### 6.2 来源文件清单

| 类别 | 文件 |
|---|---|
| 迁移 SQL（13 个） | `java-service/src/main/resources/db/p05_document.sql`、`p07_banned_word.sql`、`p08_audit.sql`、`p08_auth.sql`、`p08_email_avatar.sql`、`p08_email_avatar_alter.sql`、`p08_profile.sql`、`p09_chat.sql`、`p11_session_memory.sql`、`p11_session_title.sql`、`p17_daily_quota.sql`、`p18_document_delete.sql`、`p19_document_preview.sql` |
| 迁移执行脚本 | `scripts/db-migrate.sh` |
| 实体（11 个） | `java-service/src/main/java/com/ncepu/rag/entity/`：`SysUser`、`SysRole`、`SysUserRole`、`EmailVerificationCode`、`ChatSession`、`ChatMessage`、`ChatCitation`、`DocDocument`、`DocChunkMeta`、`BannedWord`、`AuditLog`（另有枚举 `DocumentStatus`、`ChatMessageStatus`、`ChatRole`） |
| Mapper（12 个） | `java-service/src/main/java/com/ncepu/rag/mapper/`：`SysUserMapper`、`SysRoleMapper`、`SysUserRoleMapper`、`EmailVerificationCodeMapper`、`ChatSessionMapper`、`ChatMessageMapper`、`ChatCitationMapper`、`DocDocumentMapper`、`DocChunkMetaMapper`、`BannedWordMapper`、`AuditLogMapper`、`DailyQuotaMapper` |
| 关键服务逻辑 | `DocumentService`、`DocumentDeletionService`、`ChatService`、`SessionService`、`BannedWordService`、`EmailCodeService`、`AuditService`、`DailyQuotaService` |
| 运行配置 | `java-service/src/main/resources/application.yml`、`docker-compose.java.yml`、`deploy/multi-host/java/docker-compose.yml` |
| 设计文档 | `docs/02-总体设计.md` §6、`docs/03-详细设计技术方案.md` §6/§7、`docs/P17-实现说明.md`、`docs/P18-实现说明.md`、`docs/P19-实现说明.md`、`docs/P11-会话记忆实现说明.md` |
| codebase-memory-mcp | 项目 `student-rag`（刷新索引：6274 节点 / 22721 边；`Table` 节点 12 个；`query_graph` 查询全部 Table 与文件对应；`search_code` 检索表名/SQL 引用） |
