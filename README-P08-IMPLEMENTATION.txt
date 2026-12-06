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
