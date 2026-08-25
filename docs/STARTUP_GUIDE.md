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
- 健康检查脚本：`.\scripts\status.ps1`（检查核心服务、8080/8554 以及 CCTV1 至 CCTV10 的本地 HLS 是否可读）
- 或：`docker compose ps`
- 管理后台：http://localhost:8080/admin （账号 `admin` / 你设的密码）
- API 就绪：http://localhost:8080/health/ready
- 本地 HLS：`http://服务器地址:8080/live-hls/live/cctv1/index.m3u8`
- RTSP/TCP 降级端口：宿主机 `8554`

发布后可执行完整直播校验，管理员密码通过环境变量传入，不会写入仓库：
```powershell
$env:IPTV_ADMIN_PASSWORD="你的管理员密码"
.\scripts\verify-live-playback.ps1
```

100 个真实 HLS 会话、持续 30 分钟的模拟压测：
```powershell
.\scripts\load-test-hls.ps1 -Sessions 100 -DurationMinutes 30
```
压测会持续读取播放列表与媒体分片，并将客户端、容器资源、主机网络和容器重启计数写入
`artifacts/hls-load-test/`。它不会停止或重建正在运行的服务。

## 首次使用必做
登录后台检查 CCTV1 至 CCTV10 的频道与上游源，再执行一次 **统一发布（publish）**。其他频道数据保留但停用。
发布后 FFmpeg 常驻拉流，保持视频原码，仅在需要时将音频规范为 AAC 或修正时序，然后推送 MediaMTX。
MediaMTX 常驻生成本地 HLS，Android TV 首选本地 HLS；HLS 有界重试仍失败时，才降级到本地 RTSP/TCP。

## 停止 / 清理
- 停止并保留数据：`.\scripts\stop.ps1` 或 `docker compose stop`
- 停止并删容器（保留卷）：`docker compose down`
- 完全重置（删除数据卷，**危险**）：`docker compose down -v`

## Android TV 客户端
`apps/android-tv` 是独立 Kotlin/Compose 工程，**不在 Docker 内运行**。需用 Android Studio 构建安装 APK 到机顶盒，
终端通过 `8080` 获取配置和播放本地 HLS，必要时通过 RTSP/TCP `8554` 降级。自动注册 + Room 缓存最近完整配置（断网可用）。

## 本地点播资源
- API 将点播文件保存在 Docker 命名卷 `vod_data` 的 `/data/vod/media`，Nginx 以只读方式通过
  `/vod-media/` 分发并支持 HTTP Range。不要直接修改卷中的 UUID 文件名。
- 单集仅接受不超过 4 GB 的 MP4，视频编码必须为 H.264，音频编码必须包含 AAC。系统只校验和转封装，
  不执行视频转码。
- 导入五类 Blender 开放电影演示数据：
  ```powershell
  docker compose exec api python -m iptv_api.seed_vod_demo
  ```
  命令可重复执行，不会创建同名同分类的重复节目，也不会自动发布。来源与署名见
  `docs/demo-vod-sources.md`。
- 登录管理端后进入“本地资源”，可维护节目、封面、分集、启停状态并查看卷内已用容量。所有改动必须
  点击统一发布后，Android TV 才会使用新目录。
- 删除已发布资源的顺序是：先停用节目/分集，统一发布，再删除。直接删除当前发布版本引用的资源会返回
  `409`，防止电视端正在播放的文件被移除。
- 验证本地文件和 Range：`pwsh .\scripts\verify-vod.ps1`。
- 现代版 APK：`apps/android-tv/app/build/outputs/apk/debug/app-debug.apk`；Android 4.4 兼容版：
  `apps/android-tv/legacy-app/build/outputs/apk/debug/legacy-app-debug.apk`。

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
