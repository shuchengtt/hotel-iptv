# IPTV 项目分析报告

> 分析日期：2026-08-18
> 项目路径：`C:\agentworks\codexworks\iptv`
> 分析范围：整体定位、技术栈、架构、模块实现、流程、安全、测试与成熟度

---

## 1. 项目定位与阶段

这是一套**面向小型酒店（≤100 间客房）的 IPTV 内部演示系统（一期原型）**，采用单酒店私有单机部署（Windows 11 + Docker Desktop）。

核心目标：**每个启用频道只从互联网/本地信号源拉流一次**，在酒店本地用 FFmpeg 转封装后通过 MediaMTX 以 RTSP over TCP 分发给所有机顶盒。机顶盒**永不直接访问上游源**，从而降低出口带宽、提升播放稳定性。

- 业务边界清晰：Web 管理后台 + Android TV 机顶盒 + 本地流媒体分发 + 内容版本发布 + 终端自动注册/心跳/监控。
- 明确**不包含**：转码/录像/回看/时移、多酒店多租户、角色权限、PMS/客控联动、远程升级、RTSP 鉴权、公网直播源抓取。
- 合规边界明确：演示用合法公开测试流或本地循环素材模拟 CCTV；正式运营须替换为授权信号并完成播控/网络安全评估。

方法论特征：采用 `superpowers` 的「spec -> plan -> 实现」分层，文档（`docs/superpowers/specs`、`/plans`）与代码高度对应，每个计划用 checkbox 任务驱动、测试先行（failing test -> 实现 -> 通过）。

---

## 2. 技术栈总览

| 层 | 技术 | 说明 |
|---|---|---|
| 流媒体核心 | MediaMTX 1.17.1 + FFmpeg/FFprobe（API 镜像内置） | 常驻拉流、RTSP over TCP 分发、HLS 供 Web 预览 |
| 后端 | Python 3.12 / FastAPI 0.115 / SQLAlchemy 2 async / asyncpg / Alembic | 业务状态 + FFmpeg 进程编排 |
| 数据库 | PostgreSQL 16 | 草稿、发布快照、终端、审计日志 |
| 管理前端 | Vue 3.5 / TypeScript 5.9 / Vite 7 / Pinia / Element Plus / hls.js | 中文后台 |
| 电视端 | Kotlin / Jetpack Compose for TV / Media3 ExoPlayer RTSP / Room / DataStore | Android 9+ 机顶盒 |
| 网关 | Nginx 1.27-alpine | 统一 HTTP 入口（管理页 / API / WS / HLS 预览） |
| 运维 | Docker Compose + PowerShell 脚本 + pytest + Playwright | 启停、状态、压测 |

---

## 3. 系统架构

### 3.1 容器拓扑（compose.yaml）
`postgres` → `mediamtx` + `api` + `admin-web`，统一经 `nginx`（宿主机 8080）暴露；MediaMTX `8554/TCP` 直连局域网。另有 `tools` profile 提供 `migrate` 与 `rtsp-load-test`。

### 3.2 网络分段（关键安全设计）
- `backend`（internal）：postgres / mediamtx / api 之间内部通信用。
- `edge`：nginx 与 mediamtx 对外暴露面。
- `egress`：api 出网拉流。
- **PostgreSQL 与 MediaMTX Control API（9997）仅限 Compose 网络，不发布到宿主机。** RTSP 8554 仅受网络隔离保护（无应用层鉴权）。

### 3.3 组件职责边界
- API 管理业务状态与 FFmpeg 生命周期，**不转发音视频**。
- MediaMTX 只读业务 DB 无关，只负责媒体发布/读取/指标。
- Android 只拿到已发布配置与本地 RTSP 地址，**永远不获取上游真实地址与密钥**。

---

## 4. 核心模块实现

### 4.1 apps/api（FastAPI 控制平面）
- **路由**：`admin_auth`（登录/会话/CSRF/改密）、`admin_content`（酒店/频道/公告/素材 CRUD）、`admin_publish`（统一发布）、`admin_runtime`（概览/流/终端/日志）、`terminal`（注册/配置/心跳 + WS）。
- **服务**：`mediamtx`（Control API 适配器）、`streams`（FFmpeg 进程管理 + 重连退避）、`publish`（发布编排 + Advisory 锁 + 回滚）、`terminal_config`（终端公开投影）、`ws_hub`（版本变更广播）、`probe`（ffprobe 校验）、`assets`、`audit`。
- **领域模型**：`Admin / DraftHotel / DraftChannel / DraftAnnouncement / Asset / PublishedVersion / CurrentPublishedVersion(单例指针) / Terminal / StreamRuntime / AuditLog`。频道 `source_type ∈ {hls, http_stream, rtsp}`，固定 `media_path` 如 `/live/<slug>`。
- **流媒体管线**：`StreamManager.build_command` 按 source_type 拼 ffmpeg，`-c copy` 仅转封装，输出 `rtmp://mediamtx:1935/<path>`；MediaMTX 暴露 RTSP(8554)/RTMP(1935)/HLS(8888, fmp4)。
- **源加密**：`SOURCE_ENCRYPTION_KEY`（Fernet）加密 `source_password` / `source_headers` / 发布快照中的 `source_url`；草稿表内源密码为明文，**安全边界在「发布时」**。

### 4.2 apps/admin-web（Vue3 后台）
- 以管理员 cookie + CSRF 调 `/api/v1/admin/*`；axios 拦截器自动注入 `X-CSRF-Token`。
- 视图：Login / Dashboard / Hotel / Channels / Announcements / Terminals / PublishHistory / Account。
- `ChannelPreviewDialog` 走 nginx 代理的 HLS（`/preview-hls<media_path>/index.m3u8`）用 hls.js 预览；`useVisiblePolling` 可见时才轮询。
- 类型严格（`contracts.ts`），与后端契约对齐。

### 4.3 apps/android-tv（机顶盒）
- 数据层：`TerminalApi`（注册/配置/心跳 + Bearer）、`ConfigSocket`（WS 30s 保活）、`ConfigRepository`（`StateFlow<ConfigState>`，Room 缓存最近完整配置）、`SettingsStore`（DataStore 存 serverUrl/deviceId/token）。
- 播放：`Media3PlaybackEngine` + `RtspMediaSource.Factory().setForceUseRtpTcp(true)`；`LiveTvScreen` 处理 DPAD/数字键/CH+/CH-。
- 行为：首启输入服务器地址→自动注册→欢迎页；仅消费 `rtsp_url`；断网用最近缓存；每 30s 心跳，90s 无心跳判离线；`BootReceiver` 开机自启。

---

## 5. 核心业务流程

### 5.1 草稿 → 发布 → 终端推送
编辑存草稿（不影响线上）→ 点击发布 → `PublishService.publish` 持 PostgreSQL Advisory 锁（防并发）→ 建公开/加密私有双负载快照 → ffprobe 全量校验启用源（要求 H.264/H.265 + AAC）→ 在 `/_candidate/<job>/<slug>` 起候选流等 MediaMTX ready → 切到正式 `/live/<slug>` → 原子切换 `CurrentPublishedVersion` → `WsHub` 广播 `config_published` → 终端 5s 内拉新配置。失败则停候选流、恢复旧版、不通知终端。

### 5.2 常驻拉流与重连
每个启用频道常驻一个 FFmpeg 进程；异常退出由 `StreamManager` 自动重启，退避 1/2/5/10/30s 后每 30s；单频道异常不波及他频道、不重启 MediaMTX。状态机：`disabled/starting/running/reconnecting/error`，以 MediaMTX 路径就绪为准。容器重启后按当前已发布版本恢复全部启用频道。

---

## 6. 安全设计评估

- 管理员：Argon2 摘要 + HMAC 签名 HttpOnly cookie；变更操作需 CSRF；连续 5 次失败锁 15 分钟；改密吊销全部会话。
- 终端：Bearer + `X-Device-Id`，`token_hash=sha256`；配置接口 ETag/304；令牌不用于 RTSP。
- 上游敏感信息 Fernet 加密，管理页脱敏展示；终端配置投影**不含**上游地址/账号/密钥/草稿/MediaMTX 地址。
- 图片上传限 MIME/扩展名/尺寸/大小，文件名服务端生成。
- **风险点**：草稿表 `source_url/username/password` 为明文（仅发布快照加密）；单管理员无角色分级；RTSP 8554 无应用层鉴权，依赖防火墙/网络隔离；`SECRET_KEY`/`SOURCE_ENCRYPTION_KEY` 在 `.env.example` 为占位/示例值，正式部署须替换。

---

## 7. 测试与质量

- API 单测覆盖：auth / drafts / health / nginx / operations / probe / publish / runtime / streams / terminals / ws_hub（11 个测试模块），测试先行。
- 集成与性能计划（`iptv-integration-performance`）：本地生成 8 路确定性 H.264/AAC 测试源、Playwright E2E 发布交付、故障恢复、100 路 RTSP-over-TCP 压测（balanced + single-channel，30 分钟，输出 `summary.json` + `report.md`）、Android 模拟器验收。
- 代码层面**无 TODO/FIXME/NotImplemented 存根**，实现完整。

---

## 8. 完成度与成熟度

- Git 历史连贯（约 25+ 提交），三端（后端/前端/电视）与品牌资源、频道预览/删除均已落地；`android-tv` 计划任务全部标记完成。
- 存在 `.worktrees/`（`android-tv-home`、`iptv-implementation`）说明曾用 worktree 并行开发；当前 `master` 有少量未提交改动（`admin-web` 若干 spec/视图、`api/tests/test_operations.py`、`infra/mediamtx/mediamtx.yml`），属进行中微调，不影响主干可用。
- 整体处于**可演示的一期原型**完成度，工程化程度高（计划-测试-文档闭环）。

---

## 9. 风险与改进建议

1. **安全加固**：上线前替换 `SECRET_KEY`/`SOURCE_ENCRYPTION_KEY`；评估草稿表源密码明文存储；RTSP 端口用防火墙严格限制；按需引入管理员角色。
2. **功能缺口（一期明确不含，按业务需要补）**：转码/录像/回看、多酒店多租户、APK 远程升级、终端房间绑定、HLS 播放回退（Android 现仅 RTSP）。
3. **扩展性**：当前单机 ≤100 路 RTSP；多酒店/高并发需评估 MediaMTX 集群、源主备、转码算力。
4. **运维**：补充监控告警（目前为运行时概览 + 压测报告）；考虑配置备份与灾备。
5. **合规**：正式运营前完成信号授权与播控/网络安全评估（设计文档已声明）。

---

## 10. 一句话总结

这是一套**工程化程度高、文档与测试齐备的单酒店 IPTV 演示系统**：FastAPI 控制面 + FFmpeg 常驻转封装 + MediaMTX RTSP 分发 + Vue 后台 + Android TV 机顶盒，安全边界与「一份源、本地分发」架构设计清晰，一期已完成可演示，后续按业务演进补齐多租户/转码/远程运维等能力即可。
