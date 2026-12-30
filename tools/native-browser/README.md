# Fancy Music 游戏内浏览器

浏览器与点歌一样使用独立面板，Fancy Music 的侧栏只保留入口。新版菜单、标签、工作区、快捷键和原生小窗的使用范围见 [Edge 功能对照](edge.md)。

## 自动安装（Windows、Linux、macOS 的 x64 和 ARM64）

1. 将正式版 FMusic JAR 放入客户端的 `mods`，保留原有前置模组。请勿同时加载两个版本的 FMusic。
2. 默认按 `B` 直接打开浏览器，也可按 `M` 打开 Fancy Music，点侧栏的「浏览器」。输入 HTTP(S) 网址后回车。裸域名默认使用 HTTPS，普通搜索词会发送到 Bing。
3. 默认在客户端初始化时异步校验本地运行包或缓存并启动隐藏的空白页。缺少本地文件时，首次打开浏览器面板会在后台从 GitHub 下载 Electron 45.8.2。下载失败会尝试 npmmirror，两处使用相同的固定大小和 SHA-256。下载约 116～151 MiB，建议为原包和安装目录预留至少 600 MiB，站点数据与旧版目录另计。架构按运行游戏的 JVM 选择。点击浏览器工具栏的 × 可取消。无需在服务端安装运行包，玩家无需单独安装 Node.js、FFmpeg 命令行或 MCEF。

通过客户端 JVM 参数选择启动时机。预加载会占用额外内存，每次启动游戏只自动尝试一次，手动关闭后不会自动重启。

| JVM 参数 | 行为 |
| --- | --- |
| `-Dfancymusic.browserPreload=auto`（默认） | 预加载只使用本地文件。准备期间可打开面板输入网址 |
| `-Dfancymusic.browserPreload=true` | 允许在客户端初始化时就联网下载安装并启动 |
| `-Dfancymusic.browserPreload=false` | 关闭预加载，提交网址或创建标签时才启动 |

Windows 默认根目录为 `%LOCALAPPDATA%\FancyMusic\Browser\`，Linux 和 macOS 为 `~/FancyMusic/Browser/`。自动安装器将原包保存在 `cache`，按 Electron 版本和应用文件摘要分别安装到 `managed`。每次启动前校验完整文件树，损坏目录移至 `.invalid-*` 并重建。关闭游戏后可清理确认不用的旧版目录。自动安装器只使用模组指定版本。

Linux 需要本机图形会话、Electron 所需的系统共享库及可用的 Chromium 沙盒。安装器会设置程序和辅助进程的执行权限，不提权或关闭沙盒。macOS 会保留完整的 Electron.app、框架符号链接及原有签名资源，浏览器脚本与原生桥单独放在旁边的 `app/`。Linux 和 macOS 通过 CPU 传帧。安装目录所在的文件系统需要支持执行权限，macOS 还需支持符号链接。

### 手动安装和离线使用

使用旧版手动安装包的玩家请先退出游戏，将新版运行包解压到新目录并重新指定 `browserDir`，或移走旧的默认运行目录并取消该参数，使用自动安装。仅换 JAR 不会更新手动目录内的播放器适配脚本。保留独立的 `profiles` 目录即可保留站点数据。

- **已有官方原包**　设置 JVM 参数 `-Dfancymusic.browserArchive=<官方 ZIP 绝对路径>`，原包无须解压。文件名为 `electron-v45.8.2-<系统>-<架构>.zip`，系统分别为 `win32`、`linux` 和 `darwin`，架构为 `x64` 或 `arm64`。安装器只接受对应版本、架构、大小和 SHA-256 均匹配的原包。此参数仅在需要安装或修复时使用。
- **已有 FancyBrowser 运行包**　将相应平台的手动 ZIP 或 .tar.gz 解压到默认根目录，保留子目录、DLL、resources、locales 和许可证。或者设置 `-Dfancymusic.browserDir=D:\example\electron-x64` 指向直接包含可执行文件的目录。手动目录优先级依次为显式路径、默认 Electron、默认 CEF。自动安装器不会改动这些目录。旧运行包需手动换新才能使用新功能，请只使用可信来源。

| 运行包 | 解压后的相对路径 | 本地测试结果 |
| --- | --- | --- |
| FancyBrowser-Electron-win-x64.zip | `electron-x64\electron.exe` | WebM、H.264/AAC MP4、MSE 分轨播放、自动视频小窗 |
| FancyBrowser-win-x64.zip | `win-x64\FancyBrowser.exe` | WebM、整页小窗 |

| 操作 | 效果 |
| --- | --- |
| Ctrl+L、Ctrl+V、回车 | 选择地址栏，粘贴后访问 |
| Ctrl+E | 只搜索输入的内容，跳过域名补全 |
| Tab、向右或 End | 接受蓝色选中的补全部分。Backspace 或 Delete 先取消补全，Esc 收起建议 |
| 拖动标题栏空白处 | 实时移动窗口，松开后保存位置 |
| 拖动窗口边框或四角 | 双箭头指示拉伸方向，拖动时灰框预览大小，松开左键后应用并保存。音乐面板和视频小窗操作相同 |
| 双击标题栏空白处或点右上角方框 | 最大化或还原窗口。网页全屏单独控制 |
| Ctrl+T / Ctrl+W | 新建 / 关闭当前标签，最多 8 个标签 |
| Ctrl+Tab / Ctrl+Shift+Tab | 切换到下一页 / 上一页 |
| Ctrl+D / Ctrl+H | 添加或取消收藏 / 查看近期记录 |
| F5、前进和后退按钮 | 刷新或浏览历史 |
| 标签栏左侧下拉按钮、右侧加号 | 搜索或恢复标签、垂直排列、管理工作区、新建标签页。浅色主题使用浅蓝标签栏与白色地址栏，深色主题跟随播放器 |
| 网页播放器的全屏按钮 | 网页进入 HTML 全屏后覆盖整个 Minecraft 窗口，隐藏播放器侧栏、工具栏和底栏 |
| B 站画中画或「小窗」 | 优先把网站的原生文档画中画显示在游戏内。没有新版按钮时尝试把原播放器连同站点控件移进文档小窗 |
| 进入世界后点击「小窗」 | 在 HUD 继续显示同一会话，Electron 优先让正在播放的视频填满小窗 |
| 按住 Shift 点击「小窗」 | 保留整个网页视口，包括网页自己的弹幕和控件 |
| B | 在游戏中或主菜单直接打开浏览器。在游戏控制设置或 Fancy Music 快捷键设置中可改键 |
| 按住右 Alt 或打开聊天框 | 拖动标题栏移动小窗，滚轮等比缩放，右键标题栏复位。拖动四边或四角独立调整宽高。画面内的点击和滚轮交给网页。聊天界面保留键盘输入和窗外滚屏 |
| 悬停在小窗右上角按钮 | 显示「返回到标签页」或「关闭」提示 |
| 按住右 Alt 拖动音乐卡片 | 移动歌曲卡片、灵动岛、正在播放、侧边或驾驶舱歌词、点歌队列及附近听歌提示。右键卡片复位 |
| 按住右 Alt 后按空格、左右、上下 | 普通视频小窗可播放或暂停、前后跳 5 秒、调整媒体音量。文档小窗直接使用站点控件 |
| 松开右 Alt | 恢复游戏操作 |
| Esc | 依次退出网页全屏、取消输入焦点、关闭面板 |
| 最小化 / 右上角 × | 返回原面板并保留标签 / 结束浏览器进程并释放纹理 |

地址栏、页内查找、历史记录、收藏夹、标签搜索和工作区名称支持鼠标拖选和 Shift 加单击扩选。左右键移动光标，按 Ctrl 跳过单词，Home / End 移到首尾，按住 Shift 同时移动可扩选。Ctrl+A / C / X / V 分别全选、复制、剪切和粘贴。输入新内容会替换选区。

地址栏默认只查询本地记录和内置常用站点。例如，全新配置中输入 `b` 会补全 `bilibili.com`。下拉框底部可筛选历史记录、收藏夹、标签页。点击「必应联想已关」后，输入停顿约 250 毫秒会将符合条件的搜索前缀发送到必应。网址、路径和部分疑似敏感内容会被过滤，但无法识别所有私人信息。输入隐私内容前请关闭联想。网络异常时仍可使用本地建议。关闭联想不影响主动提交的搜索。

主面板和 HUD 网页都把 lwjgl3ify 整格输入换算为每格 120 单位，保留原版 LWJGL 2 的细滚增量。Electron 将短促输入拆开发给 Chromium，高速连续滚动时加快发送并保留累计位移。只按事件次数滚动的网页仍可能受到事件合并影响。查找框打开时，将鼠标移到网页上也能滚动。

「唤出光标」在浏览器关闭时也可用，可在原版控制或 Fancy Music 快捷键设置中修改。拖动位置随配置保存。聊天界面的歌曲卡片操作和左 Alt 驾驶舱歌词操作仍可用。

Electron 在主文档、同源 iframe 和开放的 Shadow DOM 中查找可见视频，优先使用正在播放的视频和识别出的播放器容器，以保留同一容器内的字幕、弹幕和控件。还原时只退出小窗开启的全屏。跨域 iframe、封闭的 Shadow DOM、Canvas 播放器或拒绝全屏的网站可能保留整页。旧 CEF 运行包只支持一个页面和整页小窗。

B 站适配范围为 HTTPS 下的 `www.bilibili.com`、`player.bilibili.com`、`live.bilibili.com`。视频页「网页全屏」优先调用播放器的全屏按钮。文档画中画通过隐藏的离屏子窗口传到游戏 HUD。按右 Alt 时只额外绘制站点来源、还原和关闭按钮。仅接受当前面板、活动标签的近期鼠标点击，网页自行派发事件无法唤出 HUD。站点更新按钮或播放器结构后若识别失败，可用地址栏右侧的小窗按钮。

网页使用 Chromium 自带的 JavaScript 环境，保留沙盒、同源策略、CSP 和站点权限限制。动态模块、Worker、fetch、Promise、Canvas 及播放器脚本有本地回归。未加入用户脚本加载器和扩展支持。

后台标签停止绘制，保留原来的播放和静音状态。点击标签页的扬声器可单独静音或恢复该标签，Ctrl+M 控制当前标签。收起面板仍保留页面及其声音。网站自身仍可在失去焦点时暂停。新版 Electron 报告任一标签或画中画正在出声时，暂时静音个人播放器、听歌房本地输出与同步点歌，阻止新原版背景音乐开始。此操作不改变用户音量、暂停状态或播放进度，所有网页停止出声后重新按播放器状态计算输出。

浏览器的 Cookie、缓存等位于上述根目录的 `profiles/<实例标识>/` 下。CEF 使用 `profile`，Electron 使用 `electron\profile`。两者互相独立，与 Apple Music 和系统浏览器隔离。近期记录只在内存保留最多 100 条，跳过带常见敏感参数的网址。主动收藏的完整网址和标题以明文存入模组配置目录的 `browser-bookmarks.tsv`，最多 500 条。请勿分享 profiles 或含有私人链接的收藏文件。

## 构建和打包

使用 Visual Studio 2022 的 C++ 桌面开发工具和 CMake 3.24 或更高版本。在仓库根目录按需构建一个后端。脚本下载固定版本的依赖并核对 SHA-256。普通 Gradle 构建不下载浏览器。

```powershell
$work = Join-Path $env:TEMP 'FMusic-browser-build'
# Electron
.\tools\native-browser\electron\build.ps1 -WorkDir $work -Bundle -Package
# CEF
.\tools\native-browser\host\build.ps1 -WorkDir $work
.\tools\native-browser\package.ps1 -Runtime "$work\native\Release"
.\gradlew.bat --offline assemble
```

原生运行包在 `build/browser/`，模组 JAR 在 `build/libs/`。Electron 45.8.2 使用官方 Windows x64 发行包和 node-api-headers 1.9.0，保留原包的 ffmpeg.dll、LICENSE、LICENSES.chromium.html 和头文件许可。若 GitHub 无法访问，可预先将同名的官方 ZIP 放入 WorkDir，脚本仍会校验哈希。CEF 156.0.35 使用 Chromium 156.0.8078.149，附带 CEF-LICENSE.txt 和 CREDITS.html。公开分发前仍需审查第三方许可、编解码器授权和更新方案。

`-Bundle` 同步所选 Windows 原生桥与头文件许可证到 `electron/windows-<架构>`。普通 Gradle 构建将已有平台的原生桥、许可证、main.js、gpu.js、features.js 和 package.json 放入 JAR 的 `fmusic-browser/`。修改原生代码后请重新执行此步骤并重建 JAR。

### 六平台工作流与官方原包

[原生构建工作流](ci.md) 包括 Windows、Linux 和 macOS 的 x64、arm64 运行包及桥接库验证。Windows 可加 `-Architecture arm64` 构建 ARM64 版。自动安装要求 JAR 中有相应架构的桥接库。六个平台可共用一个 JAR，普通 Gradle 构建从仓库内的平台目录打包原生桥。

如果 JAR 包含目标平台桥接库，也可用 `-Dfancymusic.electronDir=<目录>` 指向同平台、同架构的官方 Electron 45.8.2 原样解压目录，内含 `version` 和原始默认应用。此参数优先于 `browserDir`。模组会将自己的应用和原生桥安装到独立目录，不写入原包。缺少桥时请使用完整的 FancyBrowser 手动运行包。

### Linux 和 macOS 手动运行包构建

在目标平台上运行 `bash tools/native-browser/electron/build.sh`，可传入缓存目录作为首个参数。需要 Bash、C++17 编译器、curl、tar 和平台解压工具。脚本根据本机 CPU 选择 x64 或 arm64，验证官方 Electron ZIP 与 Node-API 头文件摘要，生成 `build/browser/FancyBrowser-Electron-<平台>-<架构>.tar.gz`。将压缩包解压至 `~/FancyMusic/Browser/` 并保留执行权限和符号链接，或用 browserDir 指向其中的 electron-x64 或 electron-arm64。macOS 的 app 目录放在 Electron.app 旁边，原应用签名文件保持原样。

以上构建步骤仅用于生成可选手动包，正常使用自动安装时玩家无须安装编译工具链。

## 原生接口

- CEF 使用 Windows 沙盒启动器和 Alloy 离屏模式。一个宿主持有一个标签页。控制消息通过子进程标准输入输出传递，UTF-8 文本字段使用 Base64。宿主拒绝本地文件导航、下载、文件选择和网页权限请求。网页没有游戏 API 桥。
- Electron 使用离屏 BrowserWindow、沙盒和上下文隔离，关闭网页 Node.js 集成，不加载 preload。主进程加载 frame.node，从继承的 Windows 管道读取命令，将位图写入与 CEF 相同布局的映射。宿主使用本地调试接口取消文件选择和设置离屏子窗口尺寸，不开放调试端口。自动小窗代码在隔离环境执行，不向网页开放游戏或原生接口。
- CPU 路径通过 Java 8 的 FileChannel 直接映射同一帧文件。头部为 64 字节，前 3 个小端 int32 依次为发布序号、宽度和高度。其后是从左上角开始、连续排列的 BGRA 像素。单写者开始写入时将序号变为奇数，完成后变为偶数。渲染线程复制前后序号不一致时放弃这一帧。
- Windows 自动管理版默认尝试 GPU。Electron 输出 D3D11 纹理，frame.node 复制到带 keyed mutex 的共享资源。FancyGpu.dll 通过 JNI 与 WGL_NV_DX_interop2 接入 OpenGL。互操作失败后保留页面并回退 CPU。手动安装版默认走 CPU。用 `-Dfancymusic.browserGpu=true` 显式尝试 GPU，或用 `-Dfancymusic.browserGpu=false` 固定 CPU。游戏日志中 `Browser GPU interop active` 代表已绘制共享纹理。GPU 传帧与视频硬件解码分别判断。
- 当前上限 1920×1080、30 FPS。普通 HUD 采用 960×540 视口，原生文档小窗为 560×315，缩放小窗只改变目标区域。活动标签共用输出通道，CPU 模式复用直接缓冲区和 OpenGL 纹理，尺寸稳定时调用 glTexSubImage2D。

## FFmpeg 与视频兼容性

本机测试使用 FFmpeg 生成 4 秒、320×180、24 FPS 的 testsrc2 测试图和静音音轨。真实网页通过 `canPlayType` 报告支持程度，再通过 `requestVideoFrameCallback` 确认视频已出帧。

| 样本 | CEF 156 | Electron 45.8.2 |
| --- | --- | --- |
| WebM，VP9 + Opus | 出帧 | 出帧 |
| MP4，H.264 + AAC | 媒体错误 4 | 出帧 |
| 上述 MP4 用 FFmpeg 转为 VP9 + Opus | 出帧 | 出帧 |
| 上述 MP4 分离音视频轨并按秒分段 | 未测试 | 两条 MSE SourceBuffer 分别缓冲至少 3 秒，视频回调越过 1.5 秒 |

独立的 ffmpeg.exe 用于生成样本、转码对照和分轨封装。它不会改变 Chromium 编译时启用的网页媒体能力。Electron 使用其自带的媒体实现，没有替换 CEF 文件，也没有截取视频站点的媒体请求。

Windows x64 的临时配置测试中，B 站一条公开视频和直播首页的视频在小窗全屏与还原前后持续出帧。YouTube 在测试网络上返回 ERR_CONNECTION_CLOSED。以上是独立浏览器测试，游戏截图回归使用本地测试图，可选低电平声音探针。实际声音、音画同步、登录、DRM、站点弹幕和视频硬件解码仍需另测。

技术参考包括 [Chromium 媒体构建说明](https://www.chromium.org/audio-video/)、[CEF 的离屏渲染接口](https://github.com/chromiumembedded/cef/blob/master/include/cef_render_handler.h)、[Electron 离屏渲染](https://www.electronjs.org/docs/latest/tutorial/offscreen-rendering)、[Electron 安全建议](https://www.electronjs.org/docs/latest/tutorial/security) 和 [FFmpeg 转码说明](https://ffmpeg.org/ffmpeg.html)。

## 回归

```powershell
.\tools\native-browser\smoke.ps1 -Runtime "$work\native\Release" -WorkDir "$work\tests"
```

Electron 测试时将 Runtime 改为构建日志中 Runtime 行给出的实际目录。独立测试需要 JDK 及带 libvpx、libopus、libx264 的 FFmpeg。它使用临时用户目录、回环 HTTP 服务和实际 Java 桥接类，验证脚本、中文字符、Ctrl+A、点击、全屏、切换视口、媒体、协议限制和退出。新版 Electron 还检查 emoji、8 个标签、MP4、MSE、暂停与跳转、音量、同源 iframe 内开放 Shadow DOM 的字幕容器、小窗还原以及重启后的测试 Cookie 和 localStorage。

使用 `python tools/native-browser/playback.py <运行目录>` 单独测 CPU 传帧。脚本生成 1920×1080、30 FPS 的 H.264 测试图和静音 AAC 音轨，输出网页视频状态及 Java 端实际收到的完整帧数。本机一次测试为 625 帧，平均 29.41 FPS。这个数值只代表该次 CPU 帧传输，不代表游戏帧率。测试公开网页时可用 BrowserPlaybackProbe，加入 JVM 参数 `-Dprobe.pin=true` 可检查全屏与恢复事件。

安装器回归直接使用正式模组 JAR。以下 Windows 示例使用本地官方 ZIP，在临时目录内检查取消、并发安装、脚本损坏及媒体库缺失。Linux 和 macOS 使用本机对应原包，额外检查权限及 macOS 框架链接修复。

```powershell
$jar = (Get-ChildItem build/libs/*.jar | Where-Object Name -NotMatch '(-dev|-sources|-javadoc)(-|\.)' |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
$test = New-Item -ItemType Directory -Path (Join-Path $work ([guid]::NewGuid().ToString('N')))
javac --release 8 -proc:none -cp "$jar" -d "$test" tools/native-browser/BrowserInstallerSmoke.java
java "-Djava.io.tmpdir=$test" -cp "$test;$jar" BrowserInstallerSmoke "$work/electron-v45.8.2-win32-x64.zip"
```

使用 `./tools/native-browser/bili-smoke.ps1 -Runtime <运行目录> -Samples <上一步的Validated目录>` 回归模拟 B 站播放器。脚本仅在临时副本中启用回环测试页适配。客户端回归时可额外设置 `-Dfmusic.debugBiliFixture=true` 并用 `-Dfancymusic.browserDir=<bili-smoke 输出目录>/electron-x64` 指向该临时副本，这时会点击本地测试页的画中画按钮，创建真正的 Document PiP 子窗口，在游戏中点击子窗口内的网页按钮并还原。可用 -Dfancymusic.browserGpu=true 检查还原主页面后是否恢复 GPU。请勿分发测试副本。真实 B 站视频页和直播页的按钮测试使用未登录、静音、阻止站点媒体请求的独立环境，验证了原播放器、弹幕层、控制条移入原生窗口与还原。实际站点播放与字幕需要另测。

客户端回归可加 `-Dfmusic.debugRequirePreload=true` 检查打开面板前浏览器已就绪并复用同一进程会话。加 `-Dfmusic.debugTabAudio=true` 后，本地网页以低电平 Web Audio 信号检查后台播放、点击扬声器静音及恢复。通过时 `browser.txt` 包含 `PRELOAD BACKGROUND_AUDIO TAB_MUTE`。日志的 `rawNotch` 表示检测到的输入单位。`SCROLL` 测试由网页脚本接管的 10 格滚动，`SPIN` 测试连续 12 个游戏刻各输入 10 格后原生滚动区的实际位移。

客户端回归使用全新的开发游戏目录。在 `FMUSIC_DEBUG_CAPTURE` 指向的目录中放入一个样本。Electron 用上一步的 `video.mp4` 改名为 `fixture.mp4`，CEF 用 `converted.webm` 改名为 `fixture.webm`。两者并存时优先用 MP4。设置 `FMUSIC_DEBUG_SCENARIO=browser`，确认客户端能找到运行包后执行 `.\gradlew.bat --offline runClient25`。使用 1280×720 测试窗口。场景自动创建临时平坦世界、通过地址栏打开回环测试页，检查全屏和 Esc 还原、同会话视频帧推进、小窗和卡片拖动、静音按钮以及关闭浏览器后的独立拖动。新版 Electron 还会检查窗口拖动和缩放、最大化还原、域名补全与取消、建议筛选和标签切换、查找框打开时的脚本滚动、标签恢复、工作区、网页右键菜单、页面查找、缩放、收起并重新进入、视频色条和点击。默认测试只用本地网页。在隔离环境中另设 JVM 参数 `-Dfmusic.debugBingHints=true` 可使用公开测试词 `b` 检查真实必应联想。检查新生成的 `browser.txt` 是否以 `PASS PANEL FULLSCREEN RESTORED HUD CURSOR CARD` 开头，当前 Electron 应另有 `WINDOW RESIZE MOVE MAXIMIZE AUTOCOMPLETE FILTERS` 和 `SCROLL`，联网联想通过时有 `BING`，启用 B 站测试时末尾另有 `DOCPIP RETURNED`。新增的 `HOTKEY CHAT RESIZE_PIP TOOLTIPS` 覆盖快捷键注册、聊天界面操作、改变小窗比例及按钮截图。`SELECTION` 覆盖反向拖选、局部替换和含补充字符的方向键选择。单独的 Gradle 退出码不能代表截图通过。
