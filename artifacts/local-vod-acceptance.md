# 本地点播功能验收记录

验收日期：2026-08-22

## 运行环境

- 管理端：http://127.0.0.1:8080
- Compose 项目：`iptv-implementation`
- 数据库迁移：`0009_local_vod`
- 当前发布版本：`1665`
- 当前发布内容：10 个直播频道、5 个点播节目
- 运行状态：PostgreSQL、MediaMTX、API、管理端、Nginx 均为 healthy
- 直播发布说明：当前发布版本继续使用原单播参数；10 个组播频道配置保留在草稿中，未覆盖。

## 演示点播数据

| 分类 | 标题 | 时长 | 分辨率 | 编码 | 文件大小 |
|---|---|---:|---:|---|---:|
| 电影 | Big Buck Bunny | 596.458 秒 | 320x180 | H.264/AAC | 64,657,027 B |
| 电视剧 | Caminandes: Gran Dillama | 146.042 秒 | 1920x1080 | H.264/AAC | 125,974,946 B |
| 综艺 | Sintel Trailer 480p | 52.208 秒 | 854x480 | H.264/AAC | 4,372,373 B |
| 动漫 | Sintel Trailer | 52.208 秒 | 1280x720 | H.264/AAC | 7,608,204 B |
| 短剧 | Sintel Trailer 1080p | 52.208 秒 | 1920x1080 | H.264/AAC | 14,621,544 B |

`scripts/verify-vod.ps1` 已对 5 个当前本地文件逐一请求 `bytes=0-1023`，全部返回
`206 Partial Content`、`Content-Range` 和 1,024 字节响应。

## 自动化验证

- API：`223 passed`；有 1 条上游 Starlette/httpx 弃用警告，无失败。
- 管理端：14 个测试文件、67 项测试通过；`vue-tsc` 和 Vite 生产构建通过。
- Android：现代版与兼容版共 100 个 Gradle 任务完成；单元测试、Lint、Debug 构建通过。
- Compose：配置校验通过，迁移执行成功，网关 `/health/ready` 返回 HTTP 200。
- 管理端登录页：桌面视口实测无文字、表单或按钮重叠；未在浏览器自动化中传输管理员密码。

## APK 交付

| 文件 | 包名 | 版本 | minSdk | 签名 | 大小 | SHA-256 |
|---|---|---|---:|---|---:|---|
| `hotel-iptv-modern-vod-debug.apk` | `com.example.iptv.demo` | `1.0.0-demo-debug` | 28 | v2 | 66,013,724 B | `BBDA4A9D3C4D738EFF14EEE6716D2FB8773B2FA87DF4A410E8E21B160AFDA6E3` |
| `hotel-iptv-android44-vod-debug.apk` | `com.example.iptv.legacy` | `1.0.1-legacy-diagnostic` | 19 | v1 + v2 | 7,440,948 B | `A60C7406C97D13D87C208D37D62D409737A6BBF50C9417E2CE1F10C8D1771BB9` |

## 未完成的设备验收

本机 Android SDK 的 ADB 当前没有在线设备，因此无法在本轮自动执行安装、DPAD 导航、硬件解码、
暂停/快进/续播和断开互联网后的真机复测。服务端文件、Range 分发、配置发布、Android 构建和签名
均已验证；上述项目仍需在 MuMu 或 192.168.81.195 机顶盒在线时执行。
