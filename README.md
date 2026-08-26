# 酒店 IPTV 系统

面向单酒店私有部署的 IPTV 管理与播放系统，由 Web 管理端、后端控制服务、本地流媒体服务和 Android TV 客户端组成。系统将每个已启用频道在服务器上常驻拉取一次，再通过酒店局域网向机顶盒分发，避免每台终端分别访问公网直播源。

当前项目定位为单机内部演示原型，界面语言为简体中文，适用于小型酒店和最多约 100 台机顶盒的功能验证。正式投入运营前，需要替换为合法授权信号源，并根据实际频道数、码率、回放和点播容量完成服务器及网络验收。

## 目录

- [产品特点](#产品特点)
- [系统架构](#系统架构)
- [核心业务流程](#核心业务流程)
- [系统功能](#系统功能)
- [技术栈](#技术栈)
- [项目目录](#项目目录)
- [快速部署](#快速部署)
- [录像与回看部署](#录像与回看部署)
- [Android TV 构建与安装](#android-tv-构建与安装)
- [使用流程](#使用流程)
- [运维与验证](#运维与验证)
- [容量与网络建议](#容量与网络建议)
- [安全与使用边界](#安全与使用边界)
- [常见问题](#常见问题)

## 产品特点

- **单酒店私有部署**：服务、配置、直播和点播数据均部署在酒店本地。
- **本地统一分发**：每个频道只拉取一路上游信号，终端只访问服务器提供的本地 HLS 或 RTSP 地址。
- **草稿与统一发布**：管理端编辑内容只修改草稿；点击“统一发布”并通过校验后，终端才会收到新版本。
- **多种直播源接入**：支持 HLS、HTTP/HTTPS 直播流、RTSP over TCP 和 UDP 组播源。
- **视频原码转封装**：视频保持 H.264 原始画质，不进行视频转码；必要时只转换或校正音频。
- **完整电视交互**：支持遥控器方向键、确认键、返回键、数字选台和频道列表。
- **内容集中管理**：酒店介绍、背景图片、频道、公告、本地点播和录像回看统一从管理端维护。
- **终端自动注册**：首次输入服务器地址后自动注册，持续心跳并接收配置发布通知。
- **离线配置保护**：Android TV 保存最近一次完整的已发布配置，短时断网时仍可进入应用。
- **新旧设备兼容**：提供 Android 9+ 现代版和 Android 4.4/API 19 兼容版两个独立 APK。

## 系统架构

### 总体架构

```mermaid
flowchart LR
    A[HLS / HTTP / RTSP / UDP组播源] --> B[FastAPI流任务编排]
    B --> C[每频道一个FFmpeg常驻进程]
    C -->|RTMP发布| D[MediaMTX直播服务]
    D -->|fMP4 HLS| E[Nginx统一网关]
    D -->|RTSP over TCP| F[Android TV]
    E -->|HLS / API / WebSocket / 点播| F
    E --> G[Vue管理端]
    G -->|草稿与统一发布| B
    B --> H[(PostgreSQL)]
    D -->|本地RTSP读取| I[录像MediaMTX]
    I --> J[(12小时fMP4录像目录)]
    J -->|HTTP回放| E
```

### 组件职责

| 组件 | 主要职责 |
|---|---|
| `nginx` | 对外提供管理端、API、WebSocket、直播 HLS、点播文件和录像回放统一入口 |
| `admin-web` | 单管理员 Web 管理端，负责内容维护、发布、终端和运行状态查看 |
| `api` | FastAPI 控制面，管理数据库、发布版本、FFmpeg进程、终端注册和运行状态 |
| `postgres` | 保存草稿、发布快照、终端、运行状态和审计记录 |
| `mediamtx` | 接收FFmpeg发布，持续生成本地fMP4 HLS，并提供RTSP over TCP分发 |
| `recorder-mediamtx` | 可选录像服务，从主MediaMTX读取已发布频道并写入12小时fMP4录像 |
| `recording-manager` | 可选录像目录、容量、清理和回放区间管理服务 |
| Android TV | 展示酒店首页、直播、回看、点播和公告，缓存最近一次已发布配置 |

### Compose 网络

| 网络 | 用途 |
|---|---|
| `backend` | PostgreSQL、API、MediaMTX等内部通信，设置为内部网络 |
| `edge` | Nginx和MediaMTX的局域网访问面 |
| `egress` | API及FFmpeg访问上游直播源和天气服务 |

PostgreSQL端口和MediaMTX控制API不发布到宿主机。宿主机默认只开放HTTP `8080/TCP`和RTSP `8554/TCP`。

## 核心业务流程

### 频道拉流与本地分发

1. 管理员在频道草稿中配置单播或组播源。
2. 发布时使用FFprobe检查编码、分辨率、关键帧、时序和解码错误。
3. 每个启用频道启动一个FFmpeg常驻进程。
4. FFmpeg保持视频原码，通过RTMP发布到MediaMTX。
5. MediaMTX同时生成本地HLS和RTSP地址。
6. Android TV优先播放本地HLS；HLS重试仍失败时可降级到本地RTSP。

直播源一期兼容要求：

- 视频编码必须为H.264。
- 最大分辨率为1920×1080。
- 音频支持AAC、MP2或AC3。
- AAC可直接复制；MP2和AC3会转为AAC。
- 音画偏移超过阈值时只对音频执行重采样校正。
- 视频始终使用原码转封装，不通过重新编码降低清晰度。

### 草稿与统一发布

1. 酒店、频道、公告和点播内容首先保存为草稿。
2. 点击“统一发布”后，后端为启用频道执行完整媒体检测。
3. 候选直播路径全部就绪后，系统原子切换当前发布版本。
4. 发布成功后通过WebSocket主动通知在线终端刷新配置。
5. 发布失败时保留上一版配置和直播，不向终端推送失败版本。

因此，管理端的普通保存操作不会立即影响电视端。

### 终端配置

1. Android TV首次启动时手动输入服务器根地址。
2. 客户端生成安装标识并自动注册，服务器签发终端令牌。
3. 客户端下载当前已发布配置，并缓存到本地。
4. 客户端定期上报Android版本、应用版本、当前频道和配置版本。
5. 发布通知到达后，客户端重新获取完整配置。

电视端配置只包含本地播放地址，不包含上游直播源地址、账号、密码或请求头。

### 录像与回看

录像功能是独立的可选Compose profile：

- 录像服务从主MediaMTX读取本地RTSP，不重复访问公网源。
- 使用fMP4格式，按分钟形成录像段。
- 最长保留12小时，超期内容自动删除。
- Android TV可按频道和时间选择回看，并处理录像空档。
- 录像磁盘不可用时，基础直播栈继续运行。

## 系统功能

### Web管理端

| 模块 | 功能 |
|---|---|
| 运行概览 | 查看频道运行、FFmpeg重连、发布/观看会话和在线终端 |
| 酒店信息 | 维护酒店名称、欢迎文字、图文介绍、电话、地址、Logo和轮播图片 |
| 频道管理 | 新增、编辑、删除、启停、排序、台标、源检测和本地已发布流预览 |
| 接入方式 | 配置HLS、HTTP/HTTPS直播流、RTSP/TCP或UDP组播地址 |
| 本地资源 | 管理电影、电视剧、综艺、动漫、短剧、封面、分集和本地MP4文件 |
| 录像管理 | 查看12小时录像状态、可播放区间、存储容量并按条件清理 |
| 公告管理 | 管理公告列表、详情、开始时间、结束时间、排序和启停状态 |
| 终端管理 | 查看终端IP、系统版本、应用版本、当前频道、配置版本和在线状态 |
| 发布记录 | 查看统一发布版本和结果 |
| 账号安全 | 修改单一管理员账号密码并注销会话 |

### Android TV端

- 首次配置服务器地址并自动注册。
- 开机自启动并进入欢迎首页。
- 自动显示当前时间、天气、温度和酒店地址对应城市。
- 酒店图片作为首页背景自动轮播。
- 首页欢迎文字和酒店介绍来自当前已发布酒店内容。
- “酒店介绍”展示完整图文介绍。
- “电视节目”进入直播，支持频道列表、上下切台和数字选台。
- 直播页可进入频道回看，选择最近12小时的可播放时间。
- “电影播放”进入本地点播目录，支持五类内容、分集播放和播放进度记忆。
- “公告信息”提供公告列表和详情，只显示当前有效期内的公告。
- HLS播放失败时按策略重试并降级到RTSP/TCP。
- 播放异常会向服务器上报限流后的诊断信息。
- 网络异常时使用最近一次已发布配置。

## 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Python 3.12、FastAPI、SQLAlchemy 2、asyncpg、Alembic |
| 数据库 | PostgreSQL 16 |
| 流媒体 | FFmpeg/FFprobe、MediaMTX 1.17.1、RTMP、RTSP/TCP、fMP4 HLS |
| 管理前端 | Vue 3、TypeScript、Vite、Pinia、Element Plus、hls.js |
| 现代电视端 | Kotlin、Jetpack Compose for TV、Android Media3、Room、DataStore |
| 兼容电视端 | Java 8、ExoPlayer 2.18、OkHttp 3.12，最低Android 4.4/API 19 |
| 网关 | Nginx 1.27 |
| 部署 | Docker Compose、PowerShell |
| 测试 | pytest、Vitest、Playwright、JUnit、Android Lint、PowerShell测试脚本 |

## 项目目录

```text
iptv/
├─ apps/
│  ├─ api/                 FastAPI后端、数据库迁移、流任务与录像协调
│  ├─ admin-web/           Vue管理端
│  └─ android-tv/
│     ├─ app/              Android 9+现代版
│     ├─ legacy-app/       Android 4.4兼容版
│     └─ scripts/          APK和画面轮播验证脚本
├─ infra/
│  ├─ mediamtx/            主直播MediaMTX配置
│  ├─ recorder-mediamtx/   录像MediaMTX配置
│  └─ nginx/               统一网关配置
├─ scripts/                启停、状态、直播/点播/回看验证和并发压测
├─ docs/                   设计、实施计划、安装和素材说明
├─ artifacts/              APK、截图和验收结果
├─ assets/                 项目静态资源
├─ compose.yaml            基础直播栈
├─ compose.recording.yaml  可选录像栈
├─ .env.example            环境变量模板
└─ README.md               项目总说明
```

运行后还会生成`.runtime/`目录，用于录像监控进程元数据和临时运行结果。该目录不是业务数据备份。

## 快速部署

### 前置条件

当前演示环境默认使用：

- Windows 11 64位
- Docker Desktop，启用WSL2后端
- Docker Compose v2
- PowerShell 5.1或更高版本
- 至少16 GB内存，建议32 GB
- 8080/TCP和8554/TCP未被其他程序占用

Linux服务器也可以直接使用Docker Engine和Compose v2手动部署，但项目提供的一键启停和验收脚本以PowerShell为主。

### 环境变量

首次启动前可以复制模板：

```powershell
Copy-Item .env.example .env
```

主要变量：

| 变量 | 说明 |
|---|---|
| `POSTGRES_DB` | PostgreSQL数据库名 |
| `POSTGRES_USER` | PostgreSQL用户 |
| `POSTGRES_PASSWORD` | PostgreSQL密码，正式部署必须修改 |
| `SECRET_KEY` | 管理会话签名密钥，正式部署必须修改 |
| `SOURCE_ENCRYPTION_KEY` | 已发布上游源敏感字段的Fernet加密密钥 |
| `SESSION_COOKIE_SECURE` | HTTPS部署时设置为`true`；本地HTTP演示保持`false` |
| `PUBLIC_RTSP_HOST` | 终端配置中的RTSP主机；留空时根据终端访问服务器的地址推导 |
| `PUBLIC_RTSP_PORT` | 对外RTSP端口，默认8554 |
| `PUBLIC_HLS_PORT` | 对外HLS/HTTP端口，默认8080 |
| `ADMIN_BOOTSTRAP_USERNAME` | 首次管理员用户名，默认`admin` |
| `ADMIN_BOOTSTRAP_PASSWORD` | 仅首次初始化使用，不应长期保存在`.env`中 |
| `IPTV_RECORDINGS_PATH` | 可选录像目录，必须为仓库外的独立绝对路径 |

`SOURCE_ENCRYPTION_KEY`一旦用于生成发布快照，不应随意更换，否则旧快照中的加密源信息将无法解密。

### Windows一键启动

```powershell
cd C:\agentworks\codexworks\iptv
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dev.ps1
```

脚本会完成以下操作：

1. 检查Docker Desktop。
2. 不存在`.env`时从`.env.example`创建。
3. 启动PostgreSQL和主MediaMTX。
4. 执行Alembic数据库迁移。
5. 首次启动时提示输入管理员密码。
6. 构建并启动API、管理端和Nginx。
7. 启动可选录像磁盘监控进程。

启动后访问：

- 管理端：`http://localhost:8080`
- API就绪检查：`http://localhost:8080/health/ready`
- RTSP服务：`rtsp://localhost:8554`

管理员用户名默认为`admin`，密码是首次迁移时输入的密码。项目没有固定默认密码。对于已经初始化的数据库，修改`ADMIN_BOOTSTRAP_PASSWORD`不会重置管理员密码。

非交互环境首次启动：

```powershell
$env:ADMIN_BOOTSTRAP_PASSWORD = "请替换为强密码"
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dev.ps1
Remove-Item Env:ADMIN_BOOTSTRAP_PASSWORD
```

### 手动部署

```powershell
Copy-Item .env.example .env

docker compose up -d --build postgres mediamtx

$env:ADMIN_BOOTSTRAP_PASSWORD = "请替换为强密码"
docker compose --profile tools run --rm --build migrate alembic upgrade head
Remove-Item Env:ADMIN_BOOTSTRAP_PASSWORD

docker compose up -d --build api nginx
```

`nginx`会自动带起`admin-web`。`migrate`和`rtsp-load-test`属于`tools` profile，日常启动不会常驻运行。

### 防火墙

酒店局域网中的机顶盒至少需要访问：

- `8080/TCP`：管理端、终端API、WebSocket、HLS、点播和回放
- `8554/TCP`：RTSP/TCP降级播放

不要将PostgreSQL、MediaMTX控制API或录像内部端口开放到酒店普通终端网段。

## 录像与回看部署

录像功能默认不写入基础Compose卷。请准备仓库以外的独立NTFS目录，例如：

```powershell
New-Item -ItemType Directory -Path D:\IPTV-Recordings
```

然后在`.env`中配置：

```dotenv
IPTV_RECORDINGS_PATH=D:\IPTV-Recordings
```

要求：

- 必须是绝对目录，不能填写磁盘根目录。
- 不能指向项目仓库或包含其他业务数据的目录。
- 运行Docker Desktop的Windows用户必须具有读写权限。
- 52路、每路4 Mbps保存12小时约需1.12 TB原始空间，建议预留至少1.5 TB。

`scripts/dev.ps1`会启动录像磁盘监控。磁盘可用时自动启用录像profile，磁盘消失时只停止录像服务，不影响直播。

手动启动录像服务：

```powershell
docker compose -f compose.yaml -f compose.recording.yaml `
  --profile recording up -d recorder-mediamtx recording-manager
```

录像状态和基线验证：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\status.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-catchup.ps1 -Phase Baseline
```

完整回看验收需要已发布频道、有效录像、终端ID和终端令牌。详细参数可直接查看脚本顶部的`param`定义。

## Android TV 构建与安装

Android工程独立于Docker运行，目录为`apps/android-tv`。需要Android SDK 35和JDK 17；Gradle Wrapper会自动下载对应Gradle版本。

### 现代版

- 最低系统：Android 9/API 28
- 包名：`com.example.iptv.demo`（debug）或`com.example.iptv`（release）
- 播放器：Android Media3

```powershell
cd apps\android-tv
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

APK输出：

```text
apps/android-tv/app/build/outputs/apk/debug/app-debug.apk
```

### Android 4.4兼容版

- 最低系统：Android 4.4/API 19
- 包名：`com.example.iptv.legacy`
- 同时声明普通桌面入口和Android TV Leanback入口
- Debug APK启用V1和V2签名，兼容旧设备安装器

```powershell
cd apps\android-tv
.\gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
powershell -NoProfile -ExecutionPolicy Bypass `
  -File .\scripts\verify-legacy-apk.ps1 `
  -ApkPath .\legacy-app\build\outputs\apk\debug\legacy-app-debug.apk
```

APK输出：

```text
apps/android-tv/legacy-app/build/outputs/apk/debug/legacy-app-debug.apk
```

更详细的旧设备安装说明见[Android 4.4兼容版安装说明](docs/android-44-legacy-installation.md)。

### 安装与服务器地址

可以通过U盘、内网文件服务或ADB手动安装：

```powershell
adb install -r .\app\build\outputs\apk\debug\app-debug.apk
```

首次启动输入的是服务器根地址，不要附加`/api/v1`、`/login`或其他接口路径。

```text
http://<服务器局域网IPv4地址>:8080
```

例如服务器IP为`192.168.81.140`时：

```text
http://192.168.81.140:8080
```

机顶盒上的`localhost`指机顶盒本身，不能填写`http://localhost:8080`。模拟器可优先使用与服务器同网段的局域网IPv4；只有模拟器明确支持宿主机别名时，才使用其专用宿主机地址。

## 使用流程

### 首次配置

1. 启动服务并访问管理端。
2. 使用`admin`和首次初始化密码登录。
3. 完善酒店名称、地址、欢迎文字和轮播图片。
4. 配置频道源并执行源检测。
5. 维护公告和点播资源。
6. 点击“统一发布”。
7. 安装Android TV APK并输入服务器局域网地址。
8. 在终端管理中确认设备在线和配置版本正确。

### 导入五条点播演示数据

```powershell
docker compose exec api python -m iptv_api.seed_vod_demo
```

该命令从Blender开放电影站点下载五类演示MP4，校验后存入`vod_data`卷。命令可重复执行，不会重复创建同分类同名称且已有分集的数据，也不会自动发布。

导入完成后进入“本地资源”检查节目并点击“统一发布”。素材来源、授权和署名见[点播演示素材来源](docs/demo-vod-sources.md)。正式运营时应替换为酒店拥有合法使用权的内容。

### 点播文件限制

- 单个文件最大4 GB。
- 容器格式必须为MP4。
- 视频必须为H.264。
- 音频必须包含AAC。
- Nginx通过`/vod-media/`提供HTTP Range，支持拖动和续播。
- 系统不对点播视频执行转码。

## 运维与验证

### 状态与日志

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\status.ps1
docker compose ps
docker compose logs -f api mediamtx nginx
```

`status.ps1`除服务和端口外，还会检查CCTV1至CCTV10的本地HLS是否已经预热。如果当前发布方案不是这10个连续频道，HLS检查会按脚本验收规则报告不满足。

### 停止服务

```powershell
# 只停止录像监控与录像服务，保留基础直播
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\stop.ps1

# 停止基础容器并保留容器和数据
docker compose stop

# 删除基础容器和网络，保留命名卷数据
docker compose down
```

完全重置会删除数据库、图片和点播卷，执行前必须确认：

```powershell
docker compose down -v
```

### 直播和点播验证

```powershell
$env:IPTV_ADMIN_PASSWORD = "管理员密码"
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-live-playback.ps1
Remove-Item Env:IPTV_ADMIN_PASSWORD

powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-vod.ps1
```

`verify-live-playback.ps1`的当前验收基线要求已发布配置恰好包含CCTV1至CCTV10。

### 并发压测

100个HLS会话，当前10个CCTV频道，持续30分钟：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File .\scripts\load-test-hls.ps1 `
  -Sessions 100 -ChannelCount 10 -DurationMinutes 30
```

100个RTSP/TCP读取会话，持续30分钟：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File .\scripts\load-test-rtsp.ps1 `
  -ReaderCount 100 -DurationSeconds 1800
```

HLS脚本会记录客户端结果、容器CPU/内存、宿主机网络和容器重启次数。`ChannelCount`假设频道路径是连续的`/live/cctv1`至`/live/cctvN`，用于52频道验收前必须先保证发布路径符合该约定。

### 自动化测试

```powershell
# API
docker compose exec api pytest

# 管理端
cd apps\admin-web
corepack enable
pnpm install --frozen-lockfile
pnpm test
pnpm build

# Android
cd ..\android-tv
.\gradlew.bat :app:testDebugUnitTest :legacy-app:testDebugUnitTest

# 基础设施和PowerShell脚本
cd ..\..
python infra\mediamtx\test_config.py
python infra\recorder-mediamtx\test_config.py
python infra\nginx\test_config.py
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\load-test-hls.tests.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-catchup.tests.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\recording-watch.tests.ps1
```

真实机顶盒的安装、遥控器、硬件解码和长时间播放仍需要单独进行设备验收，不能用单元测试代替。

## 容量与网络建议

以52路1080p、每路4 Mbps、100台机顶盒同时播放为例：

| 项目 | 理论负载 | 建议规划 |
|---|---:|---:|
| 52路上游拉流 | 208 Mbps入站 | 公网按260 Mbps以上预留 |
| 100台终端单播 | 400 Mbps出站 | 局域网按500 Mbps以上预留 |
| 12小时录像写入 | 约26 MB/s | 约1.12 TB原始容量 |
| 服务器网卡 | 1GbE理论可承载 | 正式环境推荐双口10GbE |
| 公网线路 | 理论300 Mbps可运行 | 推荐独享500 Mbps至1 Gbps |

推荐网络条件：

- 服务器以10GbE连接核心交换机。
- 所有机顶盒使用有线网络，不使用Wi-Fi承载大规模直播。
- IPTV划分独立VLAN。
- 组播网络开启IGMP Snooping和IGMP Querier。
- 接入交换机使用千兆端口，并为上联保留点播和切台突发余量。
- 局域网应接近零丢包，服务器到机顶盒延迟建议低于5 ms。

组播只有在终端直接消费组播时，才能避免100台终端产生100路下行单播。当前服务器将源统一转换为HLS/RTSP分发时，即使上游采用组播，终端侧仍按单播带宽计算。

## 安全与使用边界

- 系统当前是单管理员、单酒店模型，不包含多租户和角色权限。
- 管理端使用HttpOnly会话Cookie、CSRF校验、登录失败锁定和Argon2密码摘要。
- 终端自动注册后使用设备ID和Bearer令牌访问终端API。
- RTSP端口没有应用层鉴权，只能在受控酒店内网开放。
- 正式部署必须更换`.env.example`中的数据库密码、会话密钥和源加密密钥。
- HTTPS部署必须设置`SESSION_COOKIE_SECURE=true`并正确配置反向代理协议头。
- 上游源账号、密码和请求头属于敏感数据，不应写入日志或提交到Git。
- 当前每个频道只支持单一上游源，不具备主备源自动切换。
- 系统不执行视频转码，不能通过服务器自动修复所有损坏码流或不兼容视频编码。
- 公网源质量、关键帧间隔、网络丢包和机顶盒硬件解码能力仍会影响卡顿和切台速度。
- CCTV和其他电视节目正式使用前必须获得合法信号和传播授权。

## 常见问题

### 管理端无法登录

- 确认访问的是`http://服务器地址:8080`。
- 用户名默认为`admin`，密码是数据库首次迁移时设置的密码。
- 修改`.env`中的`ADMIN_BOOTSTRAP_PASSWORD`不会重置已有账号。
- 查看`docker compose logs api`和登录失败锁定状态。

### Android TV连接按钮不可用

- 地址必须包含`http://`或`https://`。
- 地址只能是服务器根地址，例如`http://192.168.81.140:8080`。
- 不要填写`localhost`、接口路径、查询参数或末尾说明文字。
- 检查机顶盒是否能访问服务器8080端口。

### APK提示解析错误

- Android 4.4设备必须安装`legacy-app-debug.apk`，不能安装现代版APK。
- 运行`verify-legacy-apk.ps1`检查最低SDK、Launcher入口、V1/V2签名和文件SHA-256。
- 对比复制前后的APK大小和SHA-256，排除文件损坏。

### 发布提示编码或时序不兼容

- 视频必须为H.264且不超过1080p。
- 音频必须为AAC、MP2或AC3。
- 媒体样本不能持续出现解码错误或时间戳倒退。
- 更换源或在上游使用规范转码设备修复码流；系统本身只转封装视频。

### 直播有声音但黑屏或花屏

- 检查频道运行状态中的输入/输出编码、GOP、音画偏移和最近日志。
- 使用管理端预览判断问题在上游、服务器还是机顶盒。
- 确认机顶盒支持源视频的H.264 Profile、Level、帧率和像素格式。
- 检查局域网丢包、交换机端口错误和服务器网卡驱动。

### 切台后等待数秒

- 首帧必须等待上游关键帧，GOP越长，切台等待越明显。
- HLS还受分片生成和播放缓冲影响。
- 建议直播源关键帧间隔控制在1至2秒，并保持时间戳连续。
- `hlsAlwaysRemux`已启用，可避免首次请求时才启动HLS转封装，但不能消除上游GOP带来的等待。

### 录像功能不可用

- 检查`.env`中的`IPTV_RECORDINGS_PATH`是否为有效独立绝对目录。
- 运行`scripts/status.ps1`检查watcher、录像磁盘和录像profile。
- 确认磁盘剩余容量和Docker Desktop目录共享权限。
- 录像profile异常不会阻止基础直播，请分别排查两套服务。

## 相关文档

以下文件记录了各阶段的设计和专项验收方法。部分早期文档可能保留当时的功能边界；如与当前实现存在差异，以本README、`compose.yaml`和当前代码为准。

- [项目启动指南](docs/STARTUP_GUIDE.md)
- [Android 4.4兼容版安装说明](docs/android-44-legacy-installation.md)
- [点播演示素材来源](docs/demo-vod-sources.md)
- [产品与架构设计文档](docs/superpowers/specs/2026-08-13-hotel-iptv-design.md)
- [直播稳定性设计](docs/superpowers/specs/2026-08-24-live-playback-stability-design.md)
- [本地点播设计](docs/superpowers/specs/2026-08-22-local-vod-design.md)
- [频道回看设计](docs/superpowers/specs/2026-08-23-channel-catchup-design.md)
