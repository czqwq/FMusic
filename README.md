# FMusic

Minecraft 1.7.10（Forge）音乐模组，提供服务器点歌和内置 Fancy Music 播放器。
<!-- 会不会写太多废话了?唉唉功能没问题就行 -->

使用 `/music` 和朋友点歌、投票切歌，或按 `M` 打开播放器，登录自己的音乐账号听歌。主要维护 1.7.10 版本，遇到问题欢迎提交 [Issue](https://github.com/czqwq/FMusic/issues)。

## 近期更新

- **更多声音输出选择**：Windows 可选 DirectSound、WASAPI 和 ASIO，Linux 可选 ALSA，macOS 可选 CoreAudio；也保留自动、Java Sound 和游戏声音（OpenAL）。音频组件覆盖三个系统的 x64 / ARM64。
- **输出设备下拉选择**：在播放器设置中选择输出模式和设备，改善长名称显示，并修复展开列表时文字相互遮挡的问题。
- **播放稳定性优化**：减少游戏繁忙时的音乐断续，支持调整音频缓冲，并保留续播和下一首预取。
- **外部播放器完整性检查**：“显示其它播放器”功能启动前会检查辅助文件，内容异常时停止启动。

## 主要功能

### 服务器点歌

- **搜索与点歌**：支持网易云音乐、QQ 音乐和酷狗音乐，提供歌单、排队、取消、投票切歌和插歌。
- **直链与本地音频**：支持 MP3、FLAC、OGG 和 M4A（AAC）。可播放公开音频链接，也可上传本地音频，与同服玩家共享同名歌词和封面；本地文件共享仅在当前服务器会话有效。
- **歌词与播放信息**：HUD 显示歌曲信息、滚动歌词、翻译、逐字高亮、唱片封面和进度。
- **B 站直播弹幕点歌**：连接直播间后，将“点歌XXX”弹幕加入服务器队列。
- **管理与提示**：支持空闲歌单、禁歌、禁人、静音、配置重载和经济系统；聊天帮助可点击，输入指令时显示用法提示。

### 内置播放器

- **独立浏览器**　默认按 `B` 直接打开，也可按 `M` 从侧栏进入「浏览器」。首次居中打开，拖动标题栏空白处移动，拖动边框或任意角调整大小，双击标题栏最大化或还原。右上角减号收起面板，保留页面和播放进度。客户端初始化时会在后台预加载本地浏览器。Windows、Linux 和 macOS 均支持 x64、ARM64。缺少本地运行包和缓存时，首次打开面板会按游戏 JVM 的架构自动下载安装 Electron。支持网页 JavaScript、8 个标签页、收藏、近期记录、工作区、H.264/AAC、WebM 和 MSE。
- **网页声音**　切换标签页时后台网页可以继续播放。点击标签标题左侧的扬声器可单独静音或恢复该页，无需切回。按 `Ctrl+M` 切换当前标签页的静音状态。
- **地址栏和搜索**　按 `Ctrl+L` 输入网址，支持域名补全和本地历史、收藏、标签页筛选。下拉框右下角可单独开启必应联网联想，默认关闭。按 `Ctrl+E` 直接搜索，`Ctrl+F` 查找网页内容，按住 `Ctrl` 滚轮缩放。
- **网页全屏与视频小窗**　网页全屏覆盖整个游戏窗口，Esc 返回面板。进入世界后点击 B 站播放器内的画中画或「小窗」，优先使用 Chromium 的原生文档画中画，在游戏里操作站点控件。地址栏右侧的小窗按钮可固定普通视频，按住 Shift 点击可保留整页。详见[安装与操作](tools/native-browser/README.md)、[Edge 功能对照与小窗说明](tools/native-browser/edge.md)和[跨平台构建](tools/native-browser/ci.md)。
- **唤出光标**　按住右 Alt 或打开聊天框，可操作小窗网页、拖动标题栏移动、滚轮缩放，拖动四边或四角可自由调整宽高。按住右 Alt 还可以直接拖动音乐卡片、灵动岛等 HUD 元素。右键卡片或标题栏恢复默认位置，松开按键继续游戏。无需开启浏览器，可在控制设置中重新绑定。
- **多音源与账号**：网易云、QQ 音乐、酷狗支持登录、搜索、歌单和收藏；另提供 Apple Music 登录、搜索、媒体库、推荐与电台。
- **窗口拉伸**　音乐面板、浏览器和画中画小窗共用相同的操作。移到四边或四角时，光标按方向变为双箭头。拖动时灰框预览新边界，原画面保持原尺寸，松开左键后应用并保存。拖动标题栏仍可实时移动。

- **文本编辑**　音乐搜索、列表筛选、设置、评论、听歌房、直播点播、番茄、点歌和浏览器面板的输入框共用一套操作。鼠标悬停显示 I 形光标，单击定位、拖动选取、双击选词、三击全选。用方向键或 `Home`、`End` 移动，按住 `Shift` 扩选，`Ctrl+←/→` 按词移动。`Ctrl+A/C/X/V` 分别全选、复制、剪切和粘贴，`Ctrl+Z` 撤销，`Ctrl+Y` 或 `Ctrl+Shift+Z` 重做。各输入框独立保留编辑记录，网页内的输入由 Chromium 处理。
- **播放器界面**　液态玻璃界面、列表、封面墙和封面流，支持窗口拖动缩放、高清封面、队列拖拽排序、中英文设置搜索及自定义快捷键。
- **歌词与 HUD**：大歌词页、翻译、逐字高亮、3D 世界歌词、可沿墙角折弯的墙面歌词、驾驶舱歌词，以及 Song card 和灵动岛。默认保留经典 HUD，新样式可在设置中开启。
- **音效与节拍**：10 段均衡器、音量均衡、峰值保护、变速变调、按歌记住音效、环境回声和生物节拍动画。
- **音质与缓存**：网易云提供六档音质，QQ 音乐和酷狗提供三档；播放栏可快速切换，按账号权限获取并显示实际音质。支持本地缓存、查看占用、更换目录和清理缓存。
- **续播与后台播放**：记住上次队列和进度，预取下一首；可设置游戏切到后台或单人暂停时的播放行为，以及曲首曲尾淡化。
- **听歌房与附近共享**：同服建房、邀请好友，同步歌曲、进度、暂停和速度，支持跨维度；附近共享可按距离衰减，默认关闭。双方需安装支持此功能的 FMusic，并使用各自账号的播放权限。
- **客户端直播点播台**：在侧栏连接 B 站直播间，支持弹幕点歌、版本选择、队列排序和优先播放，播完后返回个人歌单。
- **评论与收藏**：浏览网易云评论，登录后可点赞、评论、回复和删除自己的评论；可将当前歌曲加入对应音源的歌单。
- **显示其它播放器**：Windows 10+ 可显示 Spotify、Apple Music 等应用正在播放的歌曲和匹配歌词，并控制暂停、切歌及进度。

内置播放器和服务器点歌分别使用各自的账号与队列，同时只播放一套声音。在歌曲列表中右键选择“发送到点歌系统”，可将歌曲加入服务器队列。

## 安装与开始使用

1. 准备 Minecraft 1.7.10 Forge，并安装 [UniMixins](https://github.com/LegacyModdingMC/UniMixins/releases) 和 [GTNHLib](https://github.com/GTNewHorizons/GTNHLib/releases)。
2. 从 [发布页](https://github.com/czqwq/FMusic/releases) 下载 FMusic，将模组文件放入 `mods/`。多人点歌和听歌房需在服务器与参与的客户端安装相应版本。
3. 启动游戏，按 `M` 打开内置播放器，或输入 `/music help` 查看服务器点歌帮助。

音频组件随模组提供，无需另外下载。使用 ASIO 前需安装兼容设备的 ASIO 驱动；遇到播放断续时，可在播放器设置中调大“音频缓冲”，或切换输出模式、输出设备。

Apple Music 目前需要 Windows x64、.NET 8 Desktop Runtime x64 和 WebView2 Evergreen Runtime，在播放器左下角切换到 Apple Music 后登录。能否播放完整歌曲取决于账号订阅、地区和音源权限。

## 常用操作

| 操作 | 入口 |
| --- | --- |
| 打开内置播放器 | 默认按 `M`，主菜单也可打开 |
| 搜索设置 | 设置页搜索框或 `Ctrl+F` |
| 更换声音输出 | 播放器设置中的“音频输出”和“输出设备” |
| 调整音质 | 点击播放栏音质徽章，或在设置中修改 |
| 调整队列顺序 | 打开播放队列，在列表中拖动歌曲旁的六点手柄 |
| 打开大歌词页 | 点击底栏当前歌曲的封面 |
| 查看点歌帮助 | `/music help` |
| 点播音频链接 | `/music url <音频直链>` |
| 上传本地歌曲 | 客户端输入 `/music file <本地音频路径>`，含空格的路径用双引号包围 |

本地歌曲可搭配同目录同名 `.lrc`、同名图片或 `cover` / `folder` 封面。内置播放器的更多按钮可悬停查看说明和快捷键。

## 配置与账号

- **服务器点歌**：首次启动后生成 `fmusic_server/`，单人游戏同样适用。可设置默认音源、空闲歌单、管理规则与各音源账号；修改后使用 `/music reload` 重载。
- **客户端点歌显示**：设置保存在 `config/fmusic_client.json`；单人暂停跟随可使用 `/fmusic pause_at_freeze true` 开启。
- **点歌与 GT5 机器声**　在「FMusic 点歌 → 设置」中可开启「点歌时保留 GT5 机器原音量」。默认关闭，点歌出声时机器工作循环声按原音量的 25% 播放。开启后恢复原混音。开关保存在 `config/fmusic-pointsong.json` 的 `fullMachineVolume`，切换即时生效。
- **Fancy Music**：设置与播放记录保存在 `config/fmusic/dango/`。导出设置后可复制文件路径，账号资料单独保存；更换缓存目录不会迁移或删除旧缓存。
- **登录资料**：默认存入用户目录下的 `.dango/<实例标识>/`。播放器设置 →“音乐与 HUD”→“凭证存储”可查看目录，或切回游戏配置目录，重启后生效。分享整合包、配置或日志时，请勿附带 Cookie 和账号资料。
- **听歌房**：服务器配置位于 `config/fmusic/dango/listening-server.cfg`，可调整启用状态、附近共享范围和每房人数；也可使用 `/fancymusic list`、`/fancymusic create 房间名` 和 `/fancymusic join 房间名` 操作。`/dangomusic` 仍可用作兼容别名。
- **B 站直播**：服务端点歌在 `fmusic_server/bili/config.json` 设置直播间；客户端点播台可直接输入直播间号，登录资料路径可在页面中复制。
- **Apple Music 歌词**：本地歌词可放入 `config/fmusic/dango/lyrics/apple/`，命名为 `apple-<曲目ID>.ttml`、`.yrc` 或 `.lrc`；同名 `.offset` 可设置毫秒偏移，没有本地歌词时尝试匹配网易云歌词。

## 更多资料

- [Fancy Music 功能与适配说明](docs/dango-port.md)
- [扩展接口文档](docs/api.md)
- [开发与维护记录](docs/knowledge.md)

## 许可

本模组以 **GNU Affero General Public License v3.0 (AGPL-3.0)** 发布, 详见 [LICENSE](LICENSE)。

### 代码来源与致谢

| 部分 | 来源 | 许可证 |
|---|---|---|
| 主体移植 | [AllMusic](https://github.com/Coloryr/AllMusic) (Coloryr) | GPL-3.0 (与本项目兼容) |
| 内置音乐 API | [netapi](https://github.com/Coloryr/netapi) (Coloryr) | AGPL-3.0 (许可全文见 [LICENSE.netapi](src/main/resources/LICENSE.netapi)) |
| MP3 解码器 | javalayer (JavaZOOM) | LGPL |
| OGG 解码器 | jcraft jogg/jorbis | LGPL |
| FLAC 解码器 | Project Nayuki | LGPL |
| M4A/AAC 解码器 | Jay / FAAD2 移植 | LGPL 等 |
| QQ音乐 API | [AllMusic_QQMusic](https://github.com/hutuyee/AllMusic_QQMusic) (ds.haaa) | GPL-3.0 (同 AllMusic) |
| 酷狗音乐 API | [AllMusic_Kugou](https://github.com/hutuyee/AllMusic_Kugou) (ds.haaa) | GPL-3.0 (同 AllMusic) |
| B站直播弹幕点歌 | [BiliMusicBridge](https://github.com/hutuyee/BiliMusicBridge) | MIT |
| 内置客户端播放器 (液态玻璃播放器/3D 歌词/Song card/灵动岛/扫码登录/环境音效等) | [DangoMusic](https://github.com/Sorihiko/DangoMusic) (Sorihiko) | GPL-3.0 (与本项目兼容) |
| 播放队列拖拽、设置搜索、输出软限幅，以及听歌房、歌词和直播点播等功能参考 | [DangoMusic Community Edition](https://github.com/1gbc/DangoMusic-CommunityEdition) (1gbc 及贡献者) | GPL-3.0 |
| 音频设备输出 | [RtAudio](https://github.com/thestk/rtaudio) | MIT 风格许可 |
| ASIO 输出支持 | Steinberg ASIO SDK | GPL-3.0 及附带许可，见 [许可说明](src/main/resources/META-INF/licenses/Steinberg-ASIO.txt) |

按 AGPL-3.0 条款, 对本项目的使用、修改与分发需保持本许可证并保留上述版权声明;
