# Android 4.4 IPTV 兼容版安装说明

## 版本定位

Android 4.4 兼容版是独立应用，包名为 `com.example.iptv.legacy`，最低支持 Android 4.4 / API 19。它不会替换现有现代版 Android TV 应用，两者可以同时安装。

兼容版保留首次配置、自动注册、欢迎首页、酒店图片轮播、天气与时间、酒店介绍、公告、RTSP TCP/HLS 直播、心跳、配置主动推送、离线缓存和开机启动。电影入口显示“功能正在开发中”。

## 构建与验证

在 `apps/android-tv` 目录执行：

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
powershell -ExecutionPolicy Bypass -File scripts/verify-legacy-apk.ps1 `
  -ApkPath legacy-app/build/outputs/apk/debug/legacy-app-debug.apk
```

APK 输出位置：

```text
apps/android-tv/legacy-app/build/outputs/apk/debug/legacy-app-debug.apk
```

验证脚本会检查 API 19、目标 SDK 28、普通桌面入口、Leanback TV 入口、Leanback 可选声明、V1/V2 签名以及无原生 ABI 文件，并输出本次构建的 SHA-256。

## 手工安装

1. 将 `legacy-app-debug.apk` 复制到 U 盘或机顶盒可访问的内网文件位置。
2. 在机顶盒设置中允许文件管理器安装未知来源应用。
3. 在文件管理器中选择 APK 并安装。
4. 从桌面或电视应用列表打开“酒店 IPTV 兼容版”。
5. 首次启动输入服务器根地址，不要附加 `/api/v1` 等接口路径。

当前演示主机在机顶盒网段的地址为：

```text
http://192.168.81.140:8080
```

若 Windows 主机地址发生变化，以 `ipconfig` 中与机顶盒 `192.168.81.195` 同属 `192.168.81.0/24` 网段的 IPv4 地址为准。

## 遥控操作

- 首页：方向键移动焦点，确定键打开功能。
- 直播：上键切换到下一频道，下键切换到上一频道。
- 直播：数字键输入频道号，停止输入 2 秒后切换。
- 直播：左、右或确定键打开/关闭频道列表。
- 返回键：先关闭频道列表，再返回首页。

## 故障判断

- `NET-01`：服务器不可达，检查地址、Windows 防火墙和同网段连通性。
- `REG-01`：终端注册或凭据无效；必要时在管理端删除该终端后重新注册。
- `CFG-01`：没有可用的已发布配置或配置内容无效。
- `DEC-01`：机顶盒硬件解码器无法初始化。先记录频道与设备信息，不要直接引入新的 native 播放库。
- `PLY-01`：RTSP 会话建立失败。
- `SRC-01`：本地直播源超时、结束或暂时不可用。

如果安装仍提示“解析错误”，先比较机顶盒上的 APK 文件大小和 SHA-256 与验证脚本输出，排除复制不完整；再确认系统版本确为 Android 4.4.2 或更高。

Android 4.4 的 HTTPS/TLS 和根证书能力有限。兼容版不会使用忽略证书校验的连接方式，内部演示建议使用上述 HTTP 根地址。
