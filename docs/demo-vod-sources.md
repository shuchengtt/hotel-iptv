# 本地点播演示素材来源

本清单仅用于单机内部演示。所有候选文件均托管在 `download.blender.org`，项目来自
[Blender Studio Open Movies](https://studio.blender.org/films/)。Blender Studio 说明其内容通常按
CC-BY 发布，并要求以具体素材页面标注为准；历史电影沿用各项目发布时的 CC-BY 版本。

| 系统分类 | 演示节目 | 下载文件 | 项目与授权 | 署名 |
|---|---|---|---|---|
| 电影 | Big Buck Bunny | `BigBuckBunny_320x180.mp4.zip` | [项目页](https://studio.blender.org/films/big-buck-bunny/)，CC BY 3.0 | (c) 2008 Blender Foundation / bigbuckbunny.org |
| 电视剧 | Caminandes: Gran Dillama | `caminandes_gran_dillama.mp4.zip` | [Blender Open Movies 清单](https://studio.blender.org/films/)，CC BY 3.0 | Blender Foundation, Caminandes open movie project |
| 综艺 | Sintel Trailer 480p | `sintel_trailer-480p.mp4` | [项目页](https://studio.blender.org/films/sintel/)，CC BY 3.0 | (c) Blender Foundation / durian.blender.org |
| 动漫 | Sintel Trailer | `sintel_trailer-720p.mp4` | [项目页](https://studio.blender.org/films/sintel/)，CC BY 3.0 | (c) Blender Foundation / durian.blender.org |
| 短剧 | Sintel Trailer 1080p | `sintel_trailer-1080p.mp4` | [项目页](https://studio.blender.org/films/sintel/)，CC BY 3.0 | (c) Blender Foundation / durian.blender.org |

下载包是单个视频文件或只包含单个 MP4 的 ZIP，不包含独立许可证文本。种子清单因此同时保留项目页、
许可版本、署名和原始下载 URL。每次实际导入还会在 Docker 卷的
`/data/vod/demo-seed-receipt.json` 中记录下载 SHA-256、存储 SHA-256、文件大小、时长、分辨率和编码。

种子程序不会转码，也不会在授权或媒体检查失败时绕过校验。文件必须为 MP4、H.264 视频、AAC 音频；
不兼容候选不会进入数据库。演示用途之外的传播或商业使用，应重新核对项目授权和署名要求。

运行时媒体探测已排除原计划中的 `elephantsdream_teaser.mp4.zip`（非 H.264）；为控制内部演示的
下载时间，未继续采用 275 MB 的 Tears of Steel 压缩候选。综艺、动漫和短剧三条记录因此使用同一
开放电影项目的 480p、720p、1080p 三个 H.264/AAC 演示文件，分类用于验证五类目录和电视端浏览流程。
