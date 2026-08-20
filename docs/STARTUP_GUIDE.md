# IPTV 项目启动指南

> 适用于 `C:\agentworks\codexworks\iptv` 单酒店演示系统。容器编排见 `compose.yaml`，一键脚本见 `scripts/`。

## 前置条件
- Windows 11 + **Docker Desktop**（已启动，WSL2 后端）；或 Linux + Docker Engine + Compose v2
- PowerShell（运行 `dev.ps1`）；或任意 shell 跑 `docker compose`
- 首次迁移需要设置管理员初始密码环境变量 `ADMIN_BOOTSTRAP_PASSWORD`

## 方式一：一键启动（推荐，Windows）
```powershell
cd C:\agentworks\codexworks\iptv
pwsh .\scripts\dev.ps1
```
脚本自动完成：检查 Docker → 不存在则复制 `.env.example` 为 `.env` → 起 `postgres`+`mediamtx` →
首次引导管理员（交互输入密码，或读取预置的 `ADMIN_BOOTSTRAP_PASSWORD`）→ `alembic upgrade head` 建表/初始化 →
起 `api`+`nginx`（自动带起 `admin-web`）。
启动完成后访问 **http://localhost:8080**。

> 非交互环境（CI/远程）需先设密码：
> ```powershell
> $env:ADMIN_BOOTSTRAP_PASSWORD="你的强密码"
> pwsh .\scripts\dev.ps1
> ```

## 方式二：手动分步
1. 准备环境：`copy .env.example .env`，按需修改 `SECRET_KEY` / `SOURCE_ENCRYPTION_KEY`（本地演示可留默认）。
2. 起基础服务：
   ```powershell
   docker compose up -d --build postgres mediamtx
   ```
3. 初始化数据库与管理员（首次必须）：
   ```powershell
   $env:ADMIN_BOOTSTRAP_PASSWORD="你的强密码"
   docker compose --profile tools run --rm migrate
   ```
4. 起应用与网关（自动带起 admin-web）：
   ```powershell
   docker compose up -d --build api nginx
   ```

## 验证
- 健康检查脚本：`.\scripts\status.ps1`（检查 postgres/mediamtx/api/nginx 健康 + 8080/8554 可达）
- 或：`docker compose ps`
- 管理后台：http://localhost:8080/admin （账号 `admin` / 你设的密码）
- API 就绪：http://localhost:8080/health/ready
- RTSP 端口：宿主机 `8554`（机顶盒连接用）

## 首次使用必做
登录后台 **添加频道（Channel）与上游源（Source，含地址/密码）**，再在后台 **发布（publish）**。
发布后 FFmpeg 才会拉流 → 转封装推 MediaMTX → RTSP 分发。系统默认**不预置任何频道**，不发布就没有可播内容。

## 停止 / 清理
- 停止并保留数据：`.\scripts\stop.ps1` 或 `docker compose stop`
- 停止并删容器（保留卷）：`docker compose down`
- 完全重置（删除数据卷，**危险**）：`docker compose down -v`

## Android TV 客户端
`apps/android-tv` 是独立 Kotlin/Compose 工程，**不在 Docker 内运行**。需用 Android Studio 构建安装 APK 到机顶盒，
机顶盒通过 RTSP `8554` 连接服务器。自动注册 + Room 缓存最近完整配置（断网可用）。

## 端口速查
| 端口 | 服务 | 说明 |
|------|------|------|
| 8080 | Nginx 网关 | 管理后台 + API 统一入口 |
| 8554 | MediaMTX RTSP | 机顶盒播放（建议防火墙收敛） |
| 9997 | MediaMTX 控制 API | 仅 backend 内网，勿外暴露 |
| 5432 | PostgreSQL | 仅 backend 内网 |

## 常见坑
- 首次忘记设 `ADMIN_BOOTSTRAP_PASSWORD` 会在迁移引导处卡住；非交互环境必须预设。
- api 镜像基于 `mwader/static-ffmpeg`，首次构建会拉较大镜像，较慢。
- `rtsp-load-test` / `migrate` 属于 `tools` profile，日常 `up` 不会启动，需 `--profile tools`。
- RTSP 8554 无应用层鉴权，正式部署须用防火墙/网络隔离兜底。
