# 拾片 · 普通 CPU 部署入口

此模块提供 Java 21、MySQL 8.0 和 Python 3.12 CPU 媒体服务的构建/编排定义。**当前只通过 Compose 2.39.4 配置解析与 Windows 脚本测试，尚未在 Docker 引擎上构建或启动。** 不能把 `config` 成功当成运行、模型推理、数据恢复或比赛整体完成。

## 环境与模式

- Linux x86_64 CPU 容器；Windows 使用 PowerShell 7.4+、已运行的 Docker Desktop Linux 容器引擎和 Compose 2.30+。Linux 也可直接使用下面的 Compose 命令。
- 建议至少 8 GiB 可用内存、15 GiB 可用磁盘，另加原视频/模型/数据库增长空间；这是资源建议，不是已测性能承诺。容器上限：Java 2.5 GiB、媒体 2.5 GiB、MySQL 1.5 GiB。CPU 分配允许共享，不要求 GPU。
- `Fresh`：独立项目 `fragpicker-fresh`，新建专用 MySQL 命名卷；不导入、覆盖或访问用户历史数据库。启动后通过已有注册页创建账号，不内置通用密码。
- `Existing`：独立项目 `fragpicker-existing`，**根本没有 MySQL 容器定义**，必须手动指定已有 MySQL 的 URL、用户和密码。`localhost` 指 API 容器自身，不是 Windows 主机；主机库可使用 Docker Desktop 的 `host.docker.internal`。
- 首次启动会执行已有 Flyway 增量迁移，不会自动批量升级历史媒体/付费分析。已有库必须先备份并在独立副本验证升级。代码回退不等于数据库降级，勿运行 Flyway clean。

## Windows 操作

在仓库根目录执行；初始化生成随机本地密钥，不打印、不覆盖已有配置。配置均由 Git 忽略；按本机账户权限保护这些文件。

```powershell
pwsh -NoProfile -File Deploy/New-Deployment.ps1 -Mode Fresh
pwsh -NoProfile -File Deploy/Deployment.ps1 -Mode Fresh -Action Config
pwsh -NoProfile -File Deploy/Deployment.ps1 -Mode Fresh -Action Up
pwsh -NoProfile -File Deploy/Deployment.ps1 -Mode Fresh -Action Status
pwsh -NoProfile -File Deploy/Deployment.ps1 -Mode Fresh -Action Logs
pwsh -NoProfile -File Deploy/Deployment.ps1 -Mode Fresh -Action Down
```

`Up` 先静默校验，再 build/up/等待健康，失败返回非零；`Down` 保留所有命名卷，不带 `-v`。脚本不改本机 Java/MySQL、现有验收环境、Server/.env 或 Android 地址。已有库入口：

```powershell
pwsh -NoProfile -File Deploy/New-Deployment.ps1 -Mode Existing
# 本地编辑 Deploy/.env.existing 的 DB_URL / DB_USERNAME / DB_PASSWORD，先完成备份。
pwsh -NoProfile -File Deploy/Deployment.ps1 -Mode Existing -Action Config
pwsh -NoProfile -File Deploy/Deployment.ps1 -Mode Existing -Action Up
```

配置模式使用 `--quiet`，不输出展开后的密钥。进程环境变量优先于 env 文件；Fresh 会拒绝被继承变量替换为远端的 DB_URL。不要将携带旧项目变量的终端当作隔离环境。

## Linux 等价命令

自行将 `.env.example` 复制为 `Deploy/.env.fresh`，填入独立随机密钥（JWT 为至少 32 随机字节的 Base64），把 `application.env.example` 复制为 `.env.application`，创建 `Deploy/models`。这些文件不能提交。模板空密钥会直接导致解析失败。

```bash
docker compose --project-name fragpicker-fresh --project-directory Deploy --env-file Deploy/.env.fresh -f Deploy/compose.yaml -f Deploy/compose.fresh.yaml config --quiet
docker compose --project-name fragpicker-fresh --project-directory Deploy --env-file Deploy/.env.fresh -f Deploy/compose.yaml -f Deploy/compose.fresh.yaml up -d --build --wait --wait-timeout 600
docker compose --project-name fragpicker-fresh --project-directory Deploy --env-file Deploy/.env.fresh -f Deploy/compose.yaml -f Deploy/compose.fresh.yaml down --timeout 60
```

已有库只使用 `compose.yaml`，项目名改为 `fragpicker-existing`，env 文件改为 `.env.existing`。Linux 命令不包含 Windows 的 Fresh URL 防误连检查，使用前自行核对数据库地址。

## 私有媒体、模型与集成

- API 默认仅绑定 `127.0.0.1:6678`；Android 继续使用已有 HTTPS 地址。对外部署须在现有反向代理中转发 API，不要把媒体/数据库端口发布出去。
- API 健康检查是 Spring readiness；数据库健康检查是真实应用用户 `SELECT 1`；媒体健康检查只验证“无令牌请求返回 401”。媒体健康**不证明** OCR/CLIP/重排模型可用。依赖使用 `service_healthy`，而不是仅检查容器进程启动。
- API 运行目录持久化在 `api-runtime` 命名卷，MySQL 数据在 `mysql-data` 命名卷；原视频与关键帧仍依赖原有私有 OSS。媒体临时文件不做永久保存。
- 媒体镜像安装现有 PP-OCR 的 RapidOCR ONNX CPU 实现和语义依赖，单 Uvicorn worker；没有引入 CUDA。图文模型和重排权重不随启动自动下载。将通过现有模型准备脚本/说明校验的权重分别置于 `Deploy/models/clip` 与 `Deploy/models/rerank`，按 MediaWorker/README.md 要求保留精确文件名/SHA。目录只读挂载，缺模型返回明确不可用；容器健康不替代模型验收。
- 本部署不新增配音、播客或字幕重建能力；不把未实现能力伪装为已部署。视觉描述默认关闭，未配置对应模型目录。
- 在 `.env.application` 按原有 Server/.env.example 配置 OSS、听悟、parsevideo、聊天密钥及价格。该文件采用 raw env_file：`KEY=值`，不要加引号，不做 `$` 替换。仅 API 接收这些凭据，媒体只接收内部 token。
- 默认关闭 AI/听悟/解析与付费工作线程；需要完整收集链时，显式打开 `PARSEVIDEO_ENABLED`、`OSS_ENABLED`、`TINGWU_ENABLED`、`INGESTION_WORKER_ENABLED`、`MEDIA_WORKER_ENABLED`、`TRANSCRIPTION_WORKER_ENABLED` 等相互依赖开关。知识提炼与日总结还需显式启用 AI 和对应 worker；视觉任务需 OSS、VISUAL_CLIENT_ENABLED、VISUAL_WORKER_ENABLED。每次修改都重新验证并查看实际失败状态，不意味着配置完即云服务可用。

## 新库备份与恢复演练入口

以下是待真实容器验收的操作，不是已经生成的备份。先停止写入/工作线程；备份还必须包括 OSS 资产、部署配置以及模型校验记录。PowerShell 7.4+ 原生命令重定向保留字节：

```powershell
docker compose --project-name fragpicker-fresh --project-directory Deploy --env-file Deploy/.env.fresh -f Deploy/compose.yaml -f Deploy/compose.fresh.yaml exec -T db sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --routines --triggers --events --hex-blob --no-tablespaces --set-gtid-purged=OFF --databases fragpicker' > fragpicker-backup.sql
if ($LASTEXITCODE -ne 0) { throw 'Backup failed; do not use the output file.' }
Get-FileHash fragpicker-backup.sql -Algorithm SHA256
```

恢复必须先在**独立项目/独立数据库卷**演练（不要对运行中的用户数据库试恢复）。重新初始化独立配置，启动独立 MySQL 后，通过其数据库客户端导入 SQL，随后比较表数、用户/视频/聊天等业务数据与 Flyway 版本，再启动 API 验证。此模块没有自动导入或删除数据库的命令；真实备份/恢复演练仍为开放验收项。

## 本模块实际验证与剩余门槛

```powershell
python -X utf8 Deploy/test_deployment.py --compose C:/path/to/verified/docker-compose.exe
```

该命令只在临时目录使用假凭据测试，13 项包含模式隔离、端口/卷、健康依赖、CPU 单进程、付费开关、密钥缺失、raw 配置、Dockerfile 白名单、Windows 初始化/防覆盖/防误连/真实 config。**不连接数据库、云服务或 Docker 引擎。** 官方 Compose 2.39.4 Windows x86_64 二进制 SHA256：`6b3bccfabcdd172e1d9e15d011b54c9b5b13b93b1153148108f55e4349055955`，与同版本发布的 checksum 一致。

剩余：干净 CPU 主机构建两个镜像、核实 Linux wheel/本地推理兼容、首次启动/重启持久化、现有数据库副本升级、整链 API/Android 测试、断网/服务异常恢复、内存与磁盘测量、备份恢复演练。当前机器未发现 Docker CLI/Desktop；只下载了校验过的独立 Compose 配置解析器，没有安装/启动引擎，也未触碰现有数据库。

依据：[Docker 启动顺序与健康依赖](https://docs.docker.com/compose/how-tos/startup-order/)、[Compose 环境变量插值与优先级](https://docs.docker.com/compose/how-tos/environment-variables/variable-interpolation/)、[Compose 2.39.4 发布](https://github.com/docker/compose/releases/tag/v2.39.4)。镜像标签固定到当前文件声明，但尚未拉取验证；正式发布还需记录实际镜像 digest 与依赖许可。
