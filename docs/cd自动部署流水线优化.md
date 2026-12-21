# CD 自动部署流水线优化

从 [v1.3.0](https://github.com/Hanin-zhang/ncepu-student-handbook-qa/actions/runs/50613852015) 到 [v1.4.0](https://github.com/Hanin-zhang/ncepu-student-handbook-qa/actions/runs/50763389187)，两次完整发布的耗时从 **67 分 09 秒降到 15 分 12 秒**，节省 **51 分 57 秒（77.4%）**。变化最大的是 Java 镜像。上一次发布要等 Java，这一次要等 Python。

## 1. 优化前后实测

两次均为推送版本标签触发，三个应用都参与构建，两台主机均部署成功。数据来自 GitHub Actions 的[优化前任务明细](https://api.github.com/repos/Hanin-zhang/ncepu-student-handbook-qa/actions/runs/50613852015/jobs)和[优化后任务明细](https://api.github.com/repos/Hanin-zhang/ncepu-student-handbook-qa/actions/runs/50763389187/jobs)。表中时长按“分:秒”记录。

| 计时范围 | v1.3.0 · `d0d2209` | v1.4.0 · `aa4c802` | 变化 |
|---|---:|---:|---:|
| 从触发到完成 | 67:09 | 15:12 | 缩短 77.4% |
| Java 构建并推送 | 64:41 | 00:58 | 缩短 98.5% |
| Python 构建并推送 | 18:13 | 06:38 | 缩短 63.6% |
| Web 构建并推送 | 01:36 | 01:47 | 增加 11 秒 |
| Java 主机同步部署文件 | 00:50 | 00:17 | 缩短 33 秒 |
| Java 主机部署任务（含同步） | 01:33 | 01:02 | 缩短 31 秒 |
| Python 主机部署任务 | 01:06 | 00:57 | 缩短 9 秒 |

三个镜像并行构建，全部成功后两台主机并行部署。表中各行存在并行和包含关系，不能直接相加。v1.4.0 从触发到第一个构建任务开始相隔 6 分 58 秒，随后到部署结束用了 8 分 14 秒。公开记录未说明这段等待由队列、审批还是其他原因造成。

**解读边界**　这是两次真实发布的对照。代码、基础镜像、网络和仓库中已有的层都可能不同。公开记录能确认步骤耗时，无法拆出本次编译与上传各占多少。核对时未找到对应的主分支 BuildKit 缓存索引，因此不能把这次提速全部归因于缓存命中，也不能据此承诺每次发布都能达到同样耗时。

## 2. 缓存命中率为什么会是 0

原先每次 CD 都用 `type=gha` 按模块读取和写入缓存。虽然 `scope=java` 等名称相同，GitHub 仍会按 Git 引用限制可见范围。新 tag 无法直接读取旧 tag 的缓存，但可以读取默认分支的缓存。CI 已有的 Maven、pip 和 npm 缓存服务于 runner 上的测试，Docker 构建需要另存 BuildKit 缓存。参见 [GitHub 缓存访问规则](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching#restrictions-for-accessing-a-cache)和 [Docker GHA 缓存说明](https://docs.docker.com/build/cache/backends/gha/)。

当前只在发布时构建镜像，省去主分支每次更新时额外占用的 runner 时间和镜像缓存空间。CD 不再通过 GitHub Actions 导入或导出 BuildKit 缓存，CI 测试用的依赖缓存保持不变。

新 runner 可能需要重新安装依赖和编译代码。即使构建报告显示零命中，腾讯云 TCR 仍可复用仓库中已有且摘要相同的镜像层，减少重复上传。部署主机也能复用本地已有的层。

## 3. 从提交到上线

```mermaid
flowchart TD
    T[推送 v* 标签或手动发布] --> D{指定已有 image_tag?}
    D -->|否| E[按目标并行构建镜像]
    E --> F[向 TCR 推送镜像]
    F --> G[全部目标镜像构建成功]
    D -->|是| H[使用已有镜像]
    G --> I[按目标部署]
    H --> I
    I --> J[Java 主机同步文件、拉取镜像]
    I --> K[Python 主机同步文件、拉取镜像]
    J --> L[执行 SQL 迁移]
    L --> M[启动 Java 和 Web 并检查健康状态]
    K --> N[启动 RAG 并检查 gRPC 端口]
```

### 发布与版本计算

[cd.yml](../.github/workflows/cd.yml) 由版本标签或手动操作触发。发布 tag 使用浅克隆，从分支手动构建则保留完整历史，供 [image-meta](../.github/actions/image-meta/action.yml) 计算版本。构建和部署均使用同一提交的时间生成镜像标签，重跑失败任务时仍能找到对应镜像。

### 减少重复构建和传输

| 模块 | 优化前 | 优化后 |
|---|---|---|
| [Java](../java-service/Dockerfile) | proto 和配置变化会使依赖步骤失效。整个可执行 JAR 放在同一层 | 先按 POM 解析运行时依赖，再复制协议、配置和主源码。用 Spring Boot 工具拆分依赖、加载器、快照依赖与应用 |
| [Python](../python-rag/Dockerfile) | 先复制业务源码，再生成 gRPC 桩，源码变动也要重新生成 | 先安装依赖和编译 proto，再复制应用与配置，复制时指定属主 |
| [Web](../web/Dockerfile) | 整个 Web 目录参与前端编译层 | 先按锁文件安装依赖，编译层只复制源码、静态资源与构建配置。Nginx 配置单独复制到运行镜像 |

本地对 Java 做过两次分层打包，仅修改应用资源。86 个依赖 JAR 的内容、文件权限和时间戳一致，依赖约 53 MiB，应用包约 593 KiB。首次推送新布局需要上传相应层。之后若依赖层摘要保持一致且 TCR 已持有该层，常规业务修改只需推送变化的应用层及相关元数据。这里的大小是本地文件体积，线上的压缩和传输字节数以实际日志为准。[Spring Boot 分层镜像说明](https://docs.spring.io/spring-boot/3.5/reference/packaging/container-images/dockerfiles.html)

### 减少无关任务和远程连接

| 发布入口 | 构建目标 | 部署目标 |
|---|---|---|
| 推送 `v*` 或手动 `all` | Java、Python、Web | 两台主机 |
| 手动 `python` | Python | Python 主机 |
| 手动 `java` 或 `web` | Java、Web | Java 主机，两者使用同一个版本标签 |
| 手动指定 `image_tag` | 跳过构建 | 按所选目标拉取已有镜像 |

[rsync-deploy](../.github/actions/rsync-deploy/action.yml) 将 Java 主机的 Compose、`db-migrate.sh` 和 `db/*.sql` 合并成一次同步。仍检查远端目录，保留服务器的 `.env`、证书和存储文件。启动新版 Java 前仍执行数据库迁移，失败时停止部署。指定旧镜像回滚不会自动回滚数据库。

## 4. 下一次如何验证

1. 发布后查看各模块的 **BuildKit 分阶段耗时**。[汇总脚本](../scripts/build-timing.awk) 从 BuildKit 日志提取安装依赖、编译、导出和推送的记录。某行缺失表示没有提取到该项，不能当作零耗时。
2. 如果安装依赖或编译较慢，分别查看 Maven、pip 和 npm 的下载与编译日志。
3. 若编译很快但 `pushing layers` 很慢，优先检查本次变化的镜像层、TCR 网络和重试记录。若触发后长时间没有任务开始，检查生产环境审批、runner 排队和 `cd-production` 并发组。
4. 后续至少记录三次同类发布，分别比较排队、构建、推送和部署。当前样本中 Python 是最慢的镜像，Web 还多用了 11 秒，这两项值得继续跟踪。
