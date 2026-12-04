# FMusic

Minecraft 1.7.10 (Forge) 音乐模组

在单模组内同时集成原 AllMusic 的 **客户端**（HUD 显示、OpenAL 流式播放、mp3/flac/ogg/m4a 解码）与
**服务端**（点歌/歌单/切歌投票/插歌/歌词/KTV/空闲歌单/音乐 API 插件系统）
常维护在1.7.10,如果有问题请发issues

## 功能

- **点播直链与本地音频**: /music url <音频直链> 可将公开可访问的 HTTP/HTTPS MP3、FLAC、OGG 或 M4A 加入队列；客户端 /music file <本地音频文件路径> 上传音频，并自动附带同目录同名 .lrc 与同名图片，或 cover / folder 图片（如有），由服务器分发给其他听众。引用包含空格的路径时使用双引号。文件共享仅在当前服务器会话有效。
- **点歌系统**: `/music` 指令 (搜索/点歌/选歌/列表/取消/投票切歌/插歌)
- **指令帮助**: `/music help [子指令...]` 多级帮助 (用法 + 说明 + 子指令), 每行都可点击把指令填入聊天框
- **输入即提示**: 打开聊天框输入 `/music ...` 时, 输入框上方实时显示当前子指令的用法与候选
- **消息 i18n**: 玩家可见文本全部在 `assets/fmusic/lang/{zh_CN,en_US}.lang`, 服务端只发 i18n key + 参数, 各客户端按自己的语言渲染 (不再有 message.json; 改文案可用资源包覆盖 lang)
- **HUD 显示**: 歌曲信息、滚动歌词、翻译歌词、KTV 逐字高亮、旋转唱片封面、播放进度条
- **音频播放**: 服务端推送播放地址, 客户端直接流式拉取播放 (HTTP Range 断点续传)
- **格式支持**: MP3 / FLAC / OGG / M4A (AAC)
- **服务端管理**: 空闲歌单、禁歌/禁人、静音、配置热重载、经济系统接口
- **直接播放**: `/music test <音频URL>` 可测试播放任意直链 (mp3/flac/ogg/m4a)
- **暂停跟随**: `/fmusic pause_at_freeze true` (单人游戏) 让按 Esc 暂停时音乐同步暂停
- **内置音乐 API**: 网易云 (netapi) + QQ音乐 (qqmusic) + 酷狗 (kugou), 配置 `defaultApi` 切换; 也支持 api/ 目录加载外部 jar
- **B站直播弹幕点歌**: 监听直播间弹幕 "点歌XXX" 自动搜索入队 (fmusic_server/bili/config.json 配置)
- **Forge 事件**: MusicPlayEvent / MusicAddEvent (可取消)
- **可点击消息按钮**: 聊天中 [点我选择]/[点我查看] 等按钮可点击执行命令 (1.7.10 兼容序列化)
- **内置客户端播放器 (移植自 DangoMusic)**: 按 `M` 打开液态玻璃播放器 (主菜单也能开), 直连网易云/QQ音乐/酷狗,
  游戏内扫码登录, 推荐/排行榜/我的歌单/搜索, 列表 ↔ 封面墙, 逐字 3D 世界歌词 (发光/抖动/文闪),
  Song card + 灵动岛, 环境音效与房间回声, 生物踩点 (支持 YSMU 等替换模型), 云盘浏览, 可自定义快捷键
  - 播放栏上的**均衡器** (10 段, 11 个预设, 自动前级) 和**变速变调** (速度 0.5x~2x, 音调 ±12 半音,
    可选"音调跟着速度"), 都能按歌记住 (同一首歌下次自动沿用)
  - **播放队列排序**：点底栏的队列按钮，切到列表视图后拖动歌曲序号左边的六点手柄。拖到列表边缘会自动滚动，松手后按新顺序播放，当前歌曲继续播放。
  - **搜索设置**：在设置页点击搜索框或按 `Ctrl+F`，可以用中英文跨分类搜索，并在结果里直接修改设置。
  - **软限幅**：音量均衡、均衡器与环境音效混合后统一限制峰值，减少增益叠加造成的削波和声像偏移。
  - **听歌房与附近共享**：同服玩家在侧栏「听歌房」建房、加入或邀请。房间同步曲目、播放进度、暂停和速度，可以跨维度；附近共享在同维度按距离衰减，默认关闭。两端均需安装支持听歌房的 FMusic。各玩家通过自己的网易云、QQ 音乐或酷狗账号取流，按账号权限播放。听歌房在服务器关闭后清空。
  - **大歌词页**：点击底栏当前歌曲的封面打开，支持逐字高亮、翻译、自动跟随和滚轮浏览。播放个人歌曲时点击歌词可跳转。
  - **世界歌词与 HUD**：设置 →「歌词」可同时开 3D 世界歌词、墙面歌词和驾驶舱歌词。3D 歌词支持自定义光晕色，墙面歌词可随准星投到方块表面并沿凹角、凸角折弯。驾驶舱歌词默认用透视侧边样式，支持左右侧、实心发光字、玻璃字、惯性和五种配色。也可切回歌词面板。开启「驾驶舱鼠标操作」后，按住左 Alt 可滚动浏览、点击歌词跳转。灵动岛可开启歌词胶囊。F1 后是否显示歌词、灵动岛、点播台和附近收听提示，可以分别设置。
  - **封面与节拍动画**：封面墙、歌单头图及封面流中央按需加载高清封面。生物弹跳连续跟拍，转圈速度可单独调节。
  - **自由视角**：进入世界后，在播放器设置页依次按 `↑ ↑ ↓ ↓ ← → ← → B A`，然后点击出现的「调试模式」。拖动标题栏可移动调试台，在台上可切换 3D 歌词、墙面歌词、发光、灵动岛和点播 HUD。进入「自由视角」后，用已绑定的移动、跳跃、潜行、冲刺键和鼠标移动镜头。Tab / Esc 回调试台，两种界面都可使用播放快捷键。
  - **Apple Music**：在内置播放器左下角切换到 Apple Music，点「登录」打开 Apple 官方授权。游戏内可搜索曲目、浏览热门榜、个人媒体库、播放列表、推荐及电台，并用底栏或快捷键控制播放。Windows x64 需要 .NET 8 Desktop Runtime x64 和 WebView2 Evergreen Runtime。首次使用时 JAR 自动解包原生播放组件，WebView2 登录资料随下方的凭证存储设置保存。
  - **登录凭证**：Windows 默认存入 `%USERPROFILE%/.dango/<实例标识>/`，Linux 等系统默认存入 `$HOME/.dango/<实例标识>/`。升级后游戏启动时迁移网易云、QQ、酷狗、客户端 B 站和 Apple Music 登录资料。设置 →「音乐与 HUD」→「凭证存储」可复制当前目录，或切回 `config/fmusic/dango/` 并在重启后生效。**切回游戏配置目录可能存在 Cookie 泄漏风险。**
  - **Apple Music 歌词**：可将本地 `apple-<曲目ID>.ttml`、`.yrc` 或 `.lrc` 放入 `config/fmusic/dango/lyrics/apple/`。同名 `.offset` 文件可设置毫秒偏移。没有本地歌词时，会用曲名、歌手和时长匹配网易云歌词。
  - **客户端 B 站直播点播台**：从侧栏进入，输入直播间号并连接。支持 `/song 歌名`、`/song 歌名 歌手`、`/song 网易云歌曲ID`、网易云单曲链接和 `/点歌`，也可以模拟弹幕。多个搜索结果可手动选版本或复制点歌指令。支持预取、排序、移除和立即播放，点播队列优先播放，随后回到个人歌单。
  - **封面流与播放设置**：在封面模式横向拖动，松手后自动播放居中的歌曲。可设置游戏后台或单人暂停时继续播放、暂停并恢复、或逐步降低音量，也可以设置曲首曲尾的淡化时间。「导出设置」将导出文件路径复制到剪贴板。
  - 鼠标停在播放栏 / 设置页的按钮上会弹出**悬浮提示**（显示按钮名称和已绑定的快捷键）
  - 设置 → **音乐与 HUD / 播放器 → 音质**可选标准（128 kbps）、高音质（默认，优先 320 kbps）和无损（FLAC），切换后立即按新档位重新加载当前歌曲（保持播放位置）；
    播放栏均衡器按钮左边的音质徽章也可以点开弹出列表快速切换（只影响本机，不影响服务端点歌和其它播放器）。
    网易云 / QQ音乐 / 酷狗按账号权限获取音频，不可用时回退并提示，播放栏显示实际音质。
    高音质和无损自动使用本地缓存（上限 1 GiB，超过 7 天未使用的条目会被清理，单曲最多 128 MiB）；请求的档位暂时拿不到时，会复用已有较低档位的缓存（按缓存里的真实音质显示，不冒充所选档位；这种复用不会续期，最多 7 天后会重新尝试所选档位）。
    设置 → **音乐与 HUD / 音频缓存**使用相对于游戏目录的路径，默认显示 `config/fmusic/dango/audio_cache`，点击输入框保留原路径；Ctrl+A 全选后可输入或粘贴替换，回车保存，留空或点击“恢复默认目录”恢复默认。
    原有绝对路径仍可使用，同盘路径自动转换为相对路径，跨盘路径保留绝对形式。
    同一面板显示当前目录的磁盘占用和缓存文件数，可点击“清空缓存”并再次确认删除；后台清理不会中断正在播放的歌曲。
    更换目录不会迁移或删除旧目录中的缓存，清空仅删除当前目录里可识别的 FMusic 缓存文件，不递归删除其它文件。
    缓存按音源、账号、歌曲和实际音质隔离，试听与替代版本不缓存，低音质回退结果不会冒充所选高音质。
    标准档不读写磁盘缓存；不影响独立的服务端点歌系统，也不会改变其它播放器的音质。
  - 中间左侧的**播放模式**三态按钮 (顺序 / 随机 / 单曲循环); 红心旁边的「＋」可以**把正在放的歌
    加到自己的歌单** (网易云 / QQ音乐 / 酷狗, 需登录); 红心按音源实现 (网易云、酷狗)
  - 设置里打开**显示其它播放器**后, FMusic 没在放歌时会显示 Windows 上别的 App (Spotify、Apple Music 等)
    正在放的歌和歌词, 播放栏的上一首/暂停/下一首/进度也跟着转给那个 App (仅 Windows 10+)
  - 网易云的音质是**六档**（标准 / 较高 / 极高 / 无损 / Hi-Res / 超清母带，默认无损），QQ 音乐 / 酷狗仍是三档；
    播放栏的音质徽章按当前音源显示对应档位，点开就能换（设置里也有「网易云音质」）；切换后按新档位重新加载当前歌曲
  - 播放栏的**评论按钮**（显示评论数）打开当前歌曲的**网易云评论页**：只读浏览 + 分页加载、给评论点赞/取消、
    发表评论、回复某条评论、删除自己发的评论；写操作需要登录网易云（Cookie），没登录时输入框会提示去登录
  - **续播**：默认记住上次的队列、曲目和进度，下次进游戏恢复成暂停在原处（主动停止不恢复）；
    **音频缓冲**可在设置里调（Java Sound 输出，抗卡顿）；**下一首预取**默认开启，开始播放 5 秒后在后台
    把下一首下好放内存里，切歌直接复用（不额外占磁盘）
  - 歌曲列表里**右键任意一首歌** → 「发送到点歌系统」: 按「音源 + 歌曲 ID」把这一首直接加进**服务端的点歌队列**
    (和 `/music <音源> <歌曲ID>` 同一套权限 / 经济 / 禁歌 / 队列上限校验, 结果在播放栏提示);
    单机、局域网主机、装了本模组的服务器都能用, 右键其它地方仍然是返回上一页
  - 它和上面的服务端点歌系统是**两套完全独立**的播放系统 (各自的账号/歌单/播放链路), 同时只允许一个出声;
    上面那条右键点歌是两套系统之间唯一的桥 (只把歌**送过去**, 不接管服务端的播放)
  - HUD 三套并存 (老 HUD / Song card / 灵动岛), **默认只开老 HUD**, 新样式在播放器设置里自己开
  - 配置与登录凭证在 `config/fmusic/dango/` (均衡/变速的按歌记录在 `sound_tuning.json`); 详见 [docs/dango-port.md](docs/dango-port.md)

### 听歌房与客户端直播点播配置

- 听歌房由服务端 `config/fmusic/dango/listening-server.cfg` 管理，可以设置启用状态、附近共享范围和每房人数。游戏内 `/dangomusic list` 查看房间，`/dangomusic create 房间名` 建房，`/dangomusic join 房间名` 加入，也可在侧栏操作。
- 客户端 B 站点播使用当前凭证目录下的 `bilibili/cookie.json`。首次连接会创建文件，页面可以复制实际路径。如 B 站要求登录，将浏览器中自己账号的 Cookie 导出为 JSON 或 Cookie 请求头填入文件，再点「连接 / 重试」。服务端 B 站点歌由 `fmusic_server/bili/config.json` 管理。
- 导出的设置文件保存在 `config/fmusic/dango/`，可在退出目标实例后替换其同目录下的 `config.json`。导出文件包含播放器设置，直播间号和账号凭证单独保存在本机。

## 构建

```
gradlew.bat build
```

产物: `build/libs/FMusic-<version>.jar` (已包含 shadow 依赖并自动 relocate 到 `com.Lilith.FMusic.shadow`)。

环境要求: JDK 25 (项目 toolchain), Gradle 9.x (wrapper 自带)。

## 安装

1. 将 `FMusic-<version>.jar` 放入 `mods/` 目录
3. 服务端 (或单机) 首次启动自动生成 `fmusic_server/` 配置目录

## 运行时

- 服务端配置目录: `fmusic_server/` (config.json / ban.json / hud.json / music.json / players/) —— **单人游戏同样适用**: 客户端内嵌集成服务器,进入单机世界时也会读取该配置并运行完整音乐系统
- 客户端配置: `config/fmusic_client.json` (picSize 封面大小, queueSize 音频缓冲队列)
- 网络信道: `fmusic:channel` (仅服务端→客户端)
- 音乐 API: 内置 **netapi** (网易云音乐) / **qqmusic** (QQ音乐) / **kugou** (酷狗音乐),
  由 `fmusic_server/config.json` 的 `defaultApi` 决定使用哪个 (默认 netapi);
  自定义 API: 将实现 `IMusicApi` 的 jar 放入 `fmusic_server/api/` 后重载, 可覆盖内置
- 播放 VIP 歌曲: 浏览器登录 music.163.com 导出 cookie (JSON) 覆盖 `fmusic_server/cookie.json`, 执行 `/music reload`
- 各音源 cookie 独立: 网易云 `fmusic_server/cookie.json` / QQ音乐 `fmusic_server/QQMusic_cookie.json` /
  酷狗 `fmusic_server/Kugou_cookie.json` (后两者不存在时自动创建, `/music reload` 后生效);
  B站点歌 cookie 在 `fmusic_server/bili/cookie.json` (bili/config.json 的 cookie-file 指定)
- 酷狗点歌支持 32 位 hash、分享链接 (`https://www.kugou.com/share/xxx.html`) 与单曲页 (`/mixsong/xxx.html`);
  普通歌曲通过免签名移动端接口即可播放, VIP/付费歌曲仍需 `Kugou_cookie.json` 中的账号 Cookie
- B站点歌: 编辑 `fmusic_server/bili/config.json` 填 `room-id` (直播间号) 后执行 `/music reload`;
  `/bilimusic status` 查看连接状态, `/bilimusic request <歌名>` 手动点歌 (弹幕格式: 点歌<歌名>)

>
> `FMusic.cfg` (config/ 下) 可配置pause_at_freeze(是否在单人游戏未开启局域网联机的情况下进入Esc菜单时暂停音乐,默认false)
### 模组依赖
- [UniMixin](https://github.com/LegacyModdingMC/UniMixins/releases)(尽量下最新版吧?)
- [GTNHLib](https://github.com/GTNewHorizons/GTNHLib/releases)任意版本(别是1.0.0版本之类的就行)

## 对外 API

其他模组可以通过 `com.Lilith.FMusic.api.FMusicApi` 调用 FMusic:

- **点歌**: `addMusic(apiId, musicId, requester, callback)` (支持音源 ID / songmid / 分享链接, 异步回调)
- **搜索**: `search(apiId, keyword, callback)` / `searchSync(...)`
- **投票**: `startSwitchVote` / `startPushVote` / `agreeVote` / `cancelVote` / `getCurrentVote`
- **播放控制**: `skip` / `stopAll` / `clearQueue` / `getQueueList` / `removeFromQueue` / `resyncPlayer`
- **状态与信息**: `isEnabled` / `getApiIds` / `isPlaying` / `getNowPlaying`
- **直链即时播放**: `playUrl(player, url)` / `playUrlAll(url)`
- **消息与 HUD**: `sendMessage` / `broadcast` / `getHud` / `setHud`

完整文档(调用步骤/流程/示例/返回码): [docs/api.md](docs/api.md)

## 开发

完整发行 JAR 构建需要 .NET 8 SDK 和 NuGet 访问权限，用于打包 Windows Apple Music 组件。可用 `-PdotnetExecutable=<dotnet 路径>` 指定 SDK。如果只调试其它功能，可用 `-PbundleApplePlayer=false` 构建不含 Apple 组件的 JAR。

### Debug Capture 自动截图

给 Minecraft 客户端的 JVM 参数添加 `-Dfmusic.debugCapture=E:/IDEA/FMusic/tmp/fmusic-captures`，或在开发环境用 PowerShell 启动：

```powershell
$env:FMUSIC_DEBUG_CAPTURE = Join-Path (Get-Location) 'tmp/fmusic-captures'
try {
    .\gradlew.bat runClient '-PrunClientWorkingDirectory=tmp/fmusic-client-capture'
} finally {
    Remove-Item Env:FMUSIC_DEBUG_CAPTURE
}
```

客户端到达主菜单后，使用预设曲目、歌词和队列截图听歌房、大歌词页、B 站点播台、设置与 Apple Music，随后创建独立的单人测试存档，截图调试台、凹角和凸角墙面，以及实心和玻璃两种驾驶舱歌词。测试检查折弯字形、Tab 恢复视角和驾驶舱着色器合成。每次运行的 PNG 与 `capture.tsv` 保存在独立的 `fmusic-*` 子目录，截图结束后客户端自动退出。

- 架构说明与踩坑记录见 [docs/knowledge.md](docs/knowledge.md)
- 冒烟测试: `gradlew runServer25` (需 `run/server/eula.txt` 含 `eula=true`; **不会自动退出**, 需手动终止)
- Mixin: 早期 mixin 在 `com.Lilith.FMusic.mixins.early` (配置 `mixins.FMusic.json`),
  晚期 mixin 经 `LateMixinPlugin` 加载 (`mixins.FMusic.late.json`)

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

按 AGPL-3.0 条款, 对本项目的使用、修改与分发需保持本许可证并保留上述版权声明;
