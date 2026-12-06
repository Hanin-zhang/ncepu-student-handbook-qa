P08 Java 认证与权限实现包

安装方式（Windows PowerShell 5.1）：
1. 将本压缩包解压到项目根目录：F:\Projects\ncepu-student-handbook-qa
   选择“覆盖/合并”即可。本包只新增 Java 源文件和 scripts/run-p08.ps1。
2. 不要覆盖你现有的 java-service/pom.xml 或 java-service/src/main/resources/db/p08_auth.sql。
   你本地 pom.xml 已经添加 Spring Security 与 JJWT 0.12.5；P08 SQL 也已执行。
3. 确认 MySQL 容器已启动，且 sys_user、sys_role、sys_user_role 三张表存在。
4. 在项目根目录运行：
      .\scripts\run-p08.ps1
   脚本会读取根目录 .env；PowerShell 不会自动加载 .env，因此脚本会加载它。
   如果没有 JWT_SECRET/HMAC_SECRET，会在当前进程临时生成开发用值，不会写入文件。
   脚本会要求输入数据库密码（若 .env 未配置）以及首次管理员用户名、密码。
5. 启动后，P08AdminBootstrapRunner 会在 sys_user 中不存在该用户名时创建管理员，密码使用 BCrypt。
   如果用户名已存在，初始化器不会覆盖现有账号或密码。

已新增：
- entity: SysUser、SysRole、SysUserRole
- mapper: SysUserMapper、SysRoleMapper、SysUserRoleMapper
- dto: LoginReq、LoginResp、CurrentUserResp
- security: AuthUser、AuthException、JwtService、JwtAuthFilter、RestAuthEntryPoint、RestAccessDeniedHandler
- config: SecurityConfig、P08AdminBootstrapRunner
- service: AuthService
- controller: AuthController、AuthControllerExceptionHandler

接口：
- POST /api/auth/login  {"username":"...","password":"..."}
- GET  /api/auth/me     Authorization: Bearer <token>
- POST /api/auth/logout Authorization: Bearer <token>（黑名单开关关闭时由客户端删除 Token）
- /api/admin/** 仅 ROLE_ADMIN
- 其他 /api/** 必须登录

注意：JWT_SECRET 至少 32 个 UTF-8 字节。JWT 黑名单默认关闭；开启时使用单实例进程内 TTL Map，非多实例共享存储。

---

## P08 认证与授权时序图

### 1. 用户登录时序图

接口：POST /api/auth/login

```mermaid
sequenceDiagram
    autonumber
    actor U as 用户
    participant AC as AuthController
    participant AS as AuthService
    participant UM as SysUserMapper
    participant DB as MySQL
    participant PE as PasswordEncoder
    participant RM as SysUserRoleMapper
    participant JWT as JwtService

    U->>AC: POST /api/auth/login
    AC->>AS: login(LoginReq)
    AS->>UM: 根据 username 查询用户
    UM->>DB: SELECT sys_user
    DB-->>UM: 用户信息
    UM-->>AS: SysUser

    AS->>PE: BCrypt matches(password, password_hash)

    alt 用户不存在、账号禁用或密码错误
        PE-->>AS: 验证失败
        AS-->>AC: AuthException
        AC-->>U: HTTP 401
    else 密码验证成功
        PE-->>AS: 验证通过
        AS->>RM: 查询用户角色
        RM->>DB: 查询 sys_user_role 和 sys_role
        DB-->>RM: 角色列表
        RM-->>AS: STUDENT / ADMIN / REVIEWER

        alt 用户没有分配角色
            AS-->>AC: AuthException
            AC-->>U: HTTP 403
        else 用户拥有角色
            AS->>JWT: issue(AuthUser)
            JWT-->>AS: JWT Token
            AS->>UM: 更新 last_login_at
            UM->>DB: UPDATE sys_user
            DB-->>UM: 更新成功
            AS-->>AC: LoginResp
            AC-->>U: HTTP 200 + Token + roles
        end
    end
```

### 2. JWT 身份验证时序图

接口：GET /api/auth/me

```mermaid
sequenceDiagram
    autonumber
    actor U as 用户
    participant SC as SecurityFilterChain
    participant F as JwtAuthFilter
    participant JWT as JwtService
    participant CTX as SecurityContext
    participant AC as AuthController

    U->>SC: GET /api/auth/me
    Note over U,SC: Authorization: Bearer Token

    SC->>F: 执行 JWT 认证过滤器
    F->>JWT: parse(token)
    JWT->>JWT: 验证签名与有效期
    JWT->>JWT: 检查 jti 黑名单

    alt Token 有效
        JWT-->>F: AuthUser
        F->>F: roles 映射为 ROLE_*
        F->>CTX: 设置 Authentication
        F-->>SC: 继续过滤链
        SC->>AC: 调用 me()
        AC->>CTX: 获取当前 AuthUser
        AC-->>U: HTTP 200 + 用户信息
    else Token 无效、过期或已注销
        JWT-->>F: JwtException
        F->>CTX: 清除认证上下文
        SC-->>U: HTTP 401
    end
```

### 3. 用户登出时序图

接口：POST /api/auth/logout

```mermaid
sequenceDiagram
    autonumber
    actor U as 用户
    participant AC as AuthController
    participant JWT as JwtService
    participant BL as 进程内 JWT 黑名单
    participant F as JwtAuthFilter
    participant SC as SecurityFilterChain

    U->>AC: POST /api/auth/logout
    Note over U,AC: Authorization: Bearer Token

    AC->>JWT: revokeAuthorizationHeader()
    alt JWT_BLACKLIST_ENABLED=true
        JWT->>JWT: 解析 Token 获取 jti 和过期时间
        JWT->>BL: 保存 jti 与过期时间
        BL-->>JWT: 保存成功
    else 黑名单未启用
        JWT->>JWT: 跳过黑名单处理
    end

    AC-->>U: HTTP 204 No Content

    U->>SC: 携带旧 Token 请求 /api/auth/me
    SC->>F: JWT 认证
    F->>JWT: parse(token)
    JWT->>BL: 检查 jti
    BL-->>JWT: 已在黑名单
    JWT-->>F: JwtException
    F->>F: 清除 SecurityContext
    SC-->>U: HTTP 401 Unauthorized
```

### 4. 核心接口说明

| 请求方式 | 接口 | 功能 | 权限 |
|---|---|---|---|
| POST | /api/auth/login | 用户登录、签发 JWT | 匿名 |
| GET | /api/auth/me | 获取当前用户信息 | 已认证 |
| POST | /api/auth/logout | 用户登出 | 已认证 |

### 5. 权限控制说明

采用 Spring Security + JWT + 基础 RBAC。

- `/api/auth/login`：允许匿名访问。
- `/api/admin/**`：要求 ADMIN 角色。
- `/api/**`：要求完成身份认证。
- `/actuator/**`：禁止访问。
- 用户角色通过 JWT 中的 roles 字段传递。
- Spring Security 将 ADMIN 映射为 ROLE_ADMIN。
- 使用 BCryptPasswordEncoder 存储和验证密码。
- 使用无状态认证，不依赖 HttpSession。
- JWT 通过 Authorization: Bearer Header 传递。

### 6. 环境配置说明

| 环境变量 | 说明 | 配置要求 |
|---|---|---|
| JWT_SECRET | JWT 签名密钥 | 必填，至少 32 个 UTF-8 字节 |
| JWT_EXPIRE_SECONDS | Token 有效期 | 默认 7200 秒 |
| JWT_BLACKLIST_ENABLED | 是否启用 Token 黑名单 | 默认 false |

注意：

1. 黑名单使用进程内 ConcurrentHashMap 保存。
2. 开启黑名单后，登出时将 Token 的 jti 加入黑名单。
3. 当前实现适用于单实例运行，服务重启后内存黑名单会丢失，多实例部署需要共享存储。
4. 本次登出验证通过运行环境设置 JWT_BLACKLIST_ENABLED=true 完成。
5. JWT_SECRET 等敏感配置不得提交到 Git。

### 7. 本次实际验证结果

| 验证内容 | 实际结果 | 状态 |
|---|---|---|
| 管理员登录 | HTTP 200 | 通过 |
| 获取当前用户信息 | HTTP 200 | 通过 |
| 用户角色识别 | ADMIN | 通过 |
| 用户登出 | HTTP 204 | 通过 |
| 旧 Token 再次访问 | HTTP 401 | 通过 |

实际验证用户：admin

实际验证用户 ID：1

实际验证角色：ADMIN

本次完成了 P08 用户认证、JWT 签发、身份验证、角色识别和登出黑名单验证。
