# FMusic 项目知识库 (knowledge.md)

> 本文件记录 FMusic 模组 (Minecraft 1.7.10 Forge) 的代码架构、合并方式与关键机制,供后续开发参考。
> 项目来源: AllMusic (Coloryr) 的 forge_1_7_10 client+server,二合一后重打包为 com.Lilith.FMusic。

---

0.README文件不能涉及过多代码介绍,尽可能使用通俗易懂的语言描述

## 1. 项目概况

| 项目 | 值 |
|---|---|
| 游戏版本 | Minecraft 1.7.10 (Forge 10.13.4.1614) |
| 模组 | FMusic (modid = "FMusic"), 单 jar 同时含客户端+服务端逻辑 |
| 原始代码 | tmp/AllMusic-main (client/server/forge_1_7_10 平台代码 + client/src, server/src 共享核心 + codec) |
| 模板入口 | src/main/java/com/Lilith/FMusic/ (FMusic, CommonProxy, ClientProxy, Config, mixins/) |
| 内置音乐API | src/main/java/com/Lilith/FMusic/netapi/ (网易云音乐, 原 netapi-main 插件集成, 15 个类) |
| 构建 | GTNH convention (elytra-conventions + gtnhconvention), RFG 2.0.2, stable_12 映射 |
| 产物 | build/libs/FMusic-<version>.jar (shadowJar + reobf, 自动 relocate 依赖) |

## 2. 源码目录结构

```
src/main/java/com/Lilith/FMusic/
├── FMusic.java              # 主 @Mod, 生命周期事件转发给 proxy
├── CommonProxy.java         # 服务端逻辑接线 (持有 FMusicServer 实例)
├── ClientProxy.java         # 客户端逻辑接线 (持有 client.FMusic 实例)
├── Config.java              # 模板自带 Forge 配置(未使用)
├── mixins/                  # LateMixinPlugin(ILateMixinLoader) + Mixins 枚举 + TargetMod
│   └── early/               # 声音 Mixin: MixinSound, MixinLibSound (early 包,与配置 package 对应)
├── client/                  # 原 AllMusic 客户端 (平台 7 类 + core 315 类)
│   ├── FMusic.java          # 原 @Mod allmusic_client 入口 (已去 @Mod)
│   ├── CoreRenderTarget.java / PicRender.java / TexRender.java   # HUD 渲染桥实现
│   ├── IGetSound.java / IGetSoundHandler.java                    # 声音系统访问接口(mixin 实现)
│   └── core/                # FMusicCore, FMusicPlayer, FMusicHud, Point2f,
│                            #   objs/ (ConfigObj, PlayTaskObj),
│                            #   render/ (TextFrameBuffer, PictureFrameBuffer, TextureRender),
│                            #   player/decoder/ (mp3/flac/ogg/m4a 全套解码器, 共约 300 类)
├── server/                  # 原 AllMusicServer 服务端 (平台 8 类 + core 92 类)
│   ├── FMusicServer.java    # 原 @Mod allmusic_server 入口 (已去 @Mod)
│   ├── CommandForge.java    # /music 指令 (CommandBase)
│   ├── LogForge.java        # IAllMusicLogger 实现 (服务器聊天+控制台回退)
│   ├── SideForge.java       # BaseSide 实现 (Forge 侧操作/发包)
│   ├── TaskItem.java / Tasks.java  # 服务器主线程延迟任务队列
│   ├── event/ (MusicAddEvent, MusicPlayEvent)  # 可取消的 Forge 事件
│   └── core/                # FMusic(配置/启动/API), 指令系统, music/, saves/, side/, utils/, objs/
└── codec/                   # 通信协议 (12 类, 客户端服务端共用)
    ├── MusicPacketCodec.java # ByteBuf 编解码 (UTF-8 字符串/长整型)
    ├── MusicPack.java        # 包类型: LYRIC/LYRIC_KTV/INFO/PLAY/IMG/STOP/CLEAR/POS/HUD_DATA/TIME
    ├── CommandType.java      # 指令类型枚举 (与 MusicPack 对应)
    ├── KtvLyricObj.java      # KTV 逐字歌词
    └── HudPos*.java          # HUD 位置对象: HudPosObj(lyric/info/state/pic) + HudPosType(9 方向)
```

资源 (src/main/resources):
```
assets/fmusic/
├── decoder/                 # mp3 解码表 .ser (au2lin, l3reorder, lin2au, sfd) — 从类路径迁移至此
└── textures/hud/            # bg1/2/3.png, pg1/2/3.png, offset.txt(-1), pic.txt(0.83)
mixins.FMusic.json           # EARLY mixin 配置 (声音 mixin 在 client 段)
mixins.FMusic.late.json      # LATE mixin 配置 (LateMixinPlugin 加载, 当前为空)
icon.png, pack.mcmeta, mcmod.info, LICENSE
```

## 3. 生命周期与二合一接线

原架构是两个 @Mod (allmusic_client, allmusic_server) 两个 jar;合并后由 FMusic 主类统一驱动:

```
FMusic.preInit  → proxy.preInit
  CommonProxy.preInit : Config.sync + fMusicServer.commonSetup(event)
      # 注册 Forge/FML 总线、fmusic:channel 信道、AllMusic.log/side、new FMusic().init(fmusic_server/)
  ClientProxy.preInit : super + fMusicClient.preload(event)
      # 注册渲染/声音/数据包事件 + 再次注册 fmusic:channel(客户端接收用)
FMusic.init / postInit → proxy (空实现)
FMusic.serverStarting → CommonProxy: fMusicServer.onServerStarting(event)
      # 记录 MinecraftServer 实例 + 注册 /music 指令
FMusic.serverStarted  → fMusicServer.onServerStarted  → FMusic.start()
      # 启动 歌曲处理线程/歌曲播放线程/搜索线程/数据库线程 + 加载音乐 API
FMusic.serverStopping → fMusicServer.onServerStopping  → FMusic.stop()
FMusic.loadComplete   → ClientProxy: fMusicClient.test(event)
      # 从混入后的 SoundSystem 取 ALSource → FMusicCore.init(config, bridge, source) + renderInit()
```

要点:
- **信道**: 服务端 FMusicServer.channel 用于 sendTo 发包;客户端 preload 再次 newEventDrivenChannel("fmusic:channel") 用于收包。FML 按名字分发表,后者覆盖前者,两端各取所需,无需改动。
- **proxy 持有实例** (非静态调用): 原 @Mod.EventHandler 是实例方法且要 register(this),故 CommonProxy/ClientProxy 各持有一个 final 实例字段。
- **服务端代码在客户端同样运行** (集成服务器),与原版行为一致。**单人游戏实测通过** (runClient):
  - 客户端 preInit 即执行 commonSetup → 在客户端运行目录创建/读取 `fmusic_server/` (config.json/ban.json/hud.json/music.json/cookie.json/players/api)
  - 进入单机世界 → FMLServerStarting/Started 事件触发 → FMusic.start() (线程+音乐API)
  - /music 指令在单人游戏中可用, 退出时 serverStopping → FMusic.stop()
  - 客户端运行目录: run/client (gradle.properties runClientWorkingDirectory)

## 4. 通信协议 (codec)

- 信道: **fmusic:channel** (原 allmusic:channel,已改名,与原版 AllMusic 不互通)
- 编码: 1 字节 type 序号 + 各类型负载 (字符串= int 长度 + UTF-8;TIME= 2×long;POS= int;LYRIC= 3×字符串;LYRIC_KTV= 复杂结构)
- 方向: 仅服务端→客户端 (客户端无上行包)
- 客户端由 FMusicCore.packRead → packDo 按 CommandType 分发。PLAY 前调用 stopPlayMusic，仅停止背景音乐和唱片，保留机器等游戏音效。

## 5. 客户端核心

### FMusicCore (com.Lilith.FMusic.client.core)
- 静态桥 FMusicCore.bridge (AllMusicBridge 接口: 屏幕/字体/渲染层工厂/资源读取/kick)
- 配置: config/fmusic_client.json (picSize=120, queueSize=100, 首次运行生成)
- 4 线程 ScheduledExecutorService (FMusicCore.service): 图片旋转/歌词/循环/播放计时
- init(Path, bridge, IntBuffer source): 建 HttpClient + FMusicPlayer;renderInit(): 建 FMusicHud

### FMusicPlayer (OpenAL 流式播放)

**已修复的播放问题 (诊断记录):**

| 症状 | 根因 | 修复 |
|---|---|---|
| 播放到一半中断 | 服务器断流 read 返回 -1 被当 EOF; 原代码不重连且 local += -1 | read 系列: -1 且 local < Content-Length → Range 断点重连 (限 5 次); temp<0 不加 local |
| 播放中断 | 单帧解码异常直接 break 整个播放 | 解码异常容错: 连续 3 次失败才放弃, 单次失败跳过继续 |
| 播放中断/卡顿 | 单线程 下载=解码=播放, 网络慢时队列耗尽 (underrun) | 设计限制; queueSize (默认100帧≈2.6s) 可调大 |
| 播放不全 | OGG 结尾: read 返回 -1 但代码只认 bytes==0; jorbis wrote(-1) 污染 fill | OggDecoder: bytes<0 → 0 且主循环 eos=1 |
| 播放不全 | FLAC 结尾返回 len=0 空帧 (应 null) | FlacDecoder: blockSamples==0 → null |
| 播放不全 | 自然播完后线程空转不退出 (isPlay 恒 true, 等 STOP 兜底) | 播放循环加 eof 标志: 解码完毕且 AL_STOPPED → 自然结束 |
| 播放失败 | MP3 只认 0xFFFB (128kbps), 其他码率误判 OGG | 0xFF 且 (b1&0xE0)==0xE0 → MP3 |
| 计时不准 | 服务端固定 10ms 步进, 与客户端实际播放(缓冲)脱节; 客户端开播延迟 ~0.5-2s | 设计限制: 服务端可调 fixSongTime; 无法感知客户端缓冲 |

**剩余已知限制 (未改):**
- HUD 时间来自服务端 TIME 包 (每 sendDelay=1000ms 一次), 进度条 1 秒一跳
- 服务端 musicLessTime 按 length+fixSongTime 倒计时, 网络慢时客户端滞后 → 服务端先 STOP 切尾 (调大 fixSongTime 缓解)
- MP3 seek 精度 = 帧对齐 (time/26*framesize)
- 从 Minecraft SoundSystem 的 streaming 通道借用一个 AL 音频源 (ALSource)
- HTTP Range 断点续传 (FMusicPlayer 继承 InputStream, decoder 从它读)
- 格式识别: M4A(0x0000001c) / MP3(ID3 或 0xFFFB) / 其余按 OGG
- 缓冲队列: 填满 config.queueSize 个 AL buffer, 边放边回收; 音量跟随游戏"唱片机"音量

### FMusicHud (HUD 渲染)
- 组件: 图片(picRender)/状态(stateRender 时间+进度条)/信息(infoRender)/歌词(lyricRender+译文+ktv)
- 图片线程 allmusic_pic 下载+圆形裁切 (Ellipse2D clip, 比例 pic.txt=0.83), 旋转模式每 pic.speed tick 转 1°
- KTV 歌词: 按字符时间轴计算 lyricState (0~1), drawWithState 用 scissor 裁剪实现逐字高亮
- 文本滚动: 超过 maxWidth 时按 lcm 循环滚动 (TextFrameBuffer.tick)
- 位置: HudPosType 9 方向 + x/y 偏移 (getPos), 由服务端 HUD_DATA 包下发 HudPosObj JSON

### TexRender 纹理绘制修复 (u1 平铺 bug)

- 现象: 游戏内唱片/底衬纹理"爆了" (平铺成无数个小格子)
- 根因: forge_1_7_10 的 `drawPic(x, y, width, height, dir, alpha)` (bg1/bg3 使用) 中
  `u1 = width` → UV 0..pic.size(默认70) → GL_REPEAT 下纹理平铺 ~70 次
- 证据: 跨版本对比 — fabric_1_16_5+ / forge_1_20_1 / neoforge 全部是 `u1 = 1`;
  仅 forge_1_7_10 / 1_12_2 / 1_16_5 老版为 `u1 = width` (bug)
- 修复: 该重载 u1 改为 1 (完整纹理); 4 参进度条重载 `drawPic(x, y, width, alpha)`
  的 `u1 = width` 保留 (pg2 按比例显示部分纹理, 是正确行为)

### 解码器 (player/decoder)
- mp3: javalayer 移植 (SynthesisFilter 需 sfd.ser 等 4 个 .ser 解码表)
- ogg: jcraft jogg/jorbis 移植
- m4a: AAC (Jay 移植) + MP4 container 解析
- flac: Project Nayuki 移植
- 全部为内嵌代码,无外部依赖; .ser 资源现从 assets/fmusic/decoder 加载
  (JavaLayerUtils.getResourceAsStream: 先类路径, 再 Minecraft 资源包回退)

## 6. 服务端核心

### FMusic (com.Lilith.FMusic.server.core.FMusic) — 静态单例式
- 常量: SERVER_DIR="fmusic_server/", channel="fmusic:channel", channelBC="fmusic:channelbc", version="4.0.0", configVersion="402" (messageVersion 已随 message.json 一并移除, 见 §31)
- 配置文件: config.json / cookie.json / ban.json / hud.json / music.json / players/*.json / api/(API jar 目录)
- init(File): 建目录→loadConfig→BanSave/HudSave/MusicListSave 加载→MusicApiLoader 扫 api/ 目录 jar
- start(): MusicHttpClient.init + PlayMusic/PlayRuntime/MusicSearch/SaveTask 线程启动 + MUSIC_APIS 注册
- stop(): PlayRuntime/SaveTask 停止 + side.sendStop() 广播停止包
- joinPlay(player): 玩家加入延迟 joinDelay 后补发当前歌曲/图片/进度 (isSkip 检查各种禁用)

### 指令系统 (core/command)
- CommandEX 静态注册表: commandList(普通 14 个: stop/help/list/vote/mute/search/searchapi/select/nextpage/lastpage/hud/push/join/cancel) + commandAdminList(管理员 12 个: reload/next/ban/unban/banplayer/unbanplayer/delete/addlist/clearlist/clearban/clearbanplayer/test)
- CommandForge (/music) 转发: CommandEX.execute(sender, name, args) + tab 补全
  (补全返回值**必须**已按当前输入词过滤, 见 §30)
- **/music test 修复**: 原版对非整数 ID 静默无反应 (checkId 失败直接跳过);
  现支持 http/https 链接直接播放 (sendMusic(name, url) → PLAY 包), 非法 ID 给出明确反馈
- 权限: needPermission 配置开关 → side.checkPermission / adminList; 经济: IEconomy 接口 + cost 配置

### 播放逻辑 (core/music)
- PlayMusic: 播放列表(ArrayList)/点歌任务队列(ConcurrentLinkedQueue)/空闲歌单(deep 去重)/切歌投票(vote)/插歌投票(push)
- PlayRuntime: musicPlayTask 线程轮询列表→取歌→getPlayUrl→sendMusic 广播→musicLessTime 倒计时循环; time1 每 10ms 推进 musicNowTime + 歌词触发; time3 每秒处理投票/插歌/ping
- MusicSearch: 搜索线程, SearchPageObj 分页(每页 10), 结果按玩家名缓存
- MusicHttpClient: httpclient5, cookie 持久化到 cookie.json, 5s/7s 超时
- LyricSave: 时间戳→歌词行映射 (Map<Long, LyricItemObj>), KTV 逐字 (Map<Long, KtvLyricObj>)

### 侧实现 (core/side)
- BaseSide 抽象: runTask/延迟任务/权限/玩家集合/发包(send* 全家桶)/MiniMessage 消息/事件钩子(onMusicPlay/onMusicAdd)
- SideForge 实现: Tasks 延迟队列, FMLProxyPacket 发包, MinecraftForge.EVENT_BUS 事件
- IFMusicLogger: 日志接口 (LogForge 实现: 服务器在线时 addChatMessage, 否则控制台)

## 7. Mixin 机制 (UniMixins)

- **运行时依赖**: unimixins 0.3.1 (dev 环境经 gtnhgradle 自动加入 classpath; 生产环境需装 UniMixins 模组)
- **EARLY 注册**: jar manifest 属性 `TweakClass: org.spongepowered.asm.launch.MixinTweaker` + `MixinConfigs: mixins.FMusic.json` (gtnhgradle ToolchainModule 自动写入) → MixinTweaker 在 Minecraft 构造前注册配置 → 类加载时应用
- **LATE 注册**: LateMixinPlugin implements com.gtnewhorizon.gtnhmixins.ILateMixinLoader, @LateMixin 注解 → GTNHMixinsCore 在 LoaderState.CONSTRUCTING 发现并加载 (mixins.FMusic.late.json)
- **声音 Mixin (mixins/early/):**
  - MixinSound → @Mixin(paulscode.sound.SoundSystem): @Inject <init> RETURN 时记录 FMusic.sound 实例; @Shadow soundLibrary
  - MixinLibSound → @Mixin(paulscode.sound.Library): @Shadow streamingChannels/normalChannels, 实现 IGetSound
  - 目标类 paulscode 未被混淆 (Mojang 排除表), 无需 refmap 条目
  - **必须加 @Mixin(value = X, remap = false)**: 否则 AP 会因 paulscode 不在 MCP 映射中
    产生 "Unable to locate obfuscation mapping for @Shadow/@Inject" 警告。
    源码依据 (unimixins-src/org/spongepowered/tools/obfuscation/):
      AnnotatedMixin.java:    remap = annotation.getBoolean("remap", true) && targets.size() > 0
      AnnotatedMixins.java:   shouldRemap = annotation.getBoolean("remap", mixinClass.remap())
      AnnotatedMixinElementHandlerShadow.java:  if (!elem.shouldRemap()) return;  ← 跳过映射查找
      AnnotatedMixinElementHandlerInjector.java: if (... && elem.shouldRemap())  ← 跳过映射查找
    类级 remap=false 会跳过整个 mixin 的混淆映射处理(除非成员显式 remap=true), 运行行为不变
  - **必须 early**: SoundSystem 在 Minecraft 构造器(模组加载前)就创建,晚注册会漏掉注入
- **类名解析坑**: 本 fork 的 Mixin 会把配置列表中的名字无条件拼接到 "package" 前缀后, **不支持全限定名**!
  曾用 "com.Lilith.FMusic.client.mixins.MixinLibSound" 导致
  ClassNotFoundException: 'com.Lilith.FMusic.mixins.early.com.Lilith.FMusic.client.mixins.MixinLibSound'。
  正确做法: mixin 类必须放在配置 package (com.Lilith.FMusic.mixins.early) 下, 配置里写简单类名。
- 配置: mixins.FMusic.json 的 client 段列出两个声音 mixin (简单名), package = com.Lilith.FMusic.mixins.early
- refmap: mixins.FMusic.refmap.json (MCP→SRG, 由 mixin AP 生成)

## 8. HUD 贴图构造 (assets/fmusic/textures/hud)

像素分析结论 (238×238/192×192/128×10):

| 文件 | 尺寸 | 内容 | 用途 |
|---|---|---|---|
| bg1.png | 238×238 | 棕色唱片框(全幅) | 旋转模式下图片底衬 (drawPic size×size) |
| bg2.png | 192×192 | 深色圆形黑胶(内容 x16..175 圆形) | 封面圆形裁切后叠加的黑胶纹理 (pic.txt=0.83 → 裁切椭圆) |
| bg3.png | 238×238 | 顶部右侧小块灰白高光 (x175..208, y2..120) | 图片前景高光/反光 |
| pg1.png | 128×10 | 灰色进度条底 (R184) | 进度条背景 |
| pg2.png | 128×10 | 白色进度条填充 (R236) | 进度条已播放部分 (drawPic width=now/all) |
| pg3.png | 4×10 | 青色滑块 (R175 G244 B244) | 进度条当前位置滑块 |
| offset.txt | — | "-1" | 进度条 Y 偏移 (pgOffset) |
| pic.txt | — | "0.83" | 封面圆形裁切比例 (border = size×(1-0.83)) |

绘制顺序 (FMusicHud.update, rotate 模式): bg1 底衬 → picRender.draw(旋转 ang) → bg3 前景。
进度条布局: [总时长文本][pg1+pg2+pg3][当前时间文本], x = state.x + gap + 时间文本宽, y = state.y + pgOffset。

## 9. 构建与依赖

```kotlin
dependencies {
    shadowImplementation("org.apache.httpcomponents.client5:httpclient5:5.6.1")
    shadowImplementation("org.apache.httpcomponents.core5:httpcore5:5.4.2")
    shadowImplementation("org.apache.httpcomponents.core5:httpcore5-h2:5.4.2")
    shadowImplementation("net.kyori:adventure-text-minimessage:4.26.1")
    shadowImplementation("net.kyori:adventure-api:4.26.1")
    shadowImplementation("net.kyori:adventure-text-serializer-gson:4.8.1")
    shadowImplementation("net.kyori:adventure-text-serializer-legacy:4.8.1")
    shadowImplementation("net.kyori:adventure-text-serializer-plain:4.8.1")
    shadowImplementation("net.kyori:adventure-key:4.8.1")
}
```
- gradle.properties: usesShadowedDependencies=true, disableSpotless=true, disableCheckstyle=true (合并第三方代码需要)
- shadowJar 自动 relocate 到 com.Lilith.FMusic.shadow.* (minimize 默认开启)
- gson/netty/paulscode/lwjgl 由 MC 提供, 无需依赖
- Java 8 兼容注意: ScheduledExecutorService 无 close() (原代码 service.close() 已改为 shutdown())

## 10. 运行时行为与测试

- 配置目录: `fmusic_server/` (config.json, cookie.json, ban.json, hud.json, music.json, players/, api/)
- 首次启动自动生成默认配置 (check() 校验失败会覆盖)
- 线程: fmusic_task(歌曲处理) / fMusic_play(播放) / fmusic_search(搜索) / 数据库线程(SaveTask) / allmusic_pic(图片) / fmusic_run(OpenAL 播放) / fmusic_ogg
- 冒烟测试: `gradlew runServer` **不会自动退出**,需手动 kill (job_kill); 需 run/server/eula.txt 含 eula=true; 端口在 run/server/server.properties (本机 25565 被系统占用,测试用 25599)
- runClient 未实测 (声音 Mixin/HUD 渲染需进游戏验证)

## 11. 已修复的原版缺陷

1. **LogForge NPE**: 原版在 preInit (FMLServerStartingEvent 之前) 调用 AllMusic.init 打日志时 AllMusicServer.server 为 null → 空指针。修复: server 为空时回退 LOGGER.info(getUnformattedText())
2. **getFormattedText NoSuchMethodError**: IChatComponent.getFormattedText() 是 @SideOnly(CLIENT), 服务端不存在 → 改用 getUnformattedText()
3. **service.close()**: Java 8 API 无此方法 → shutdown()

## 12. 聊天消息序列化 (按钮修复)

- **问题**: adventure 4.17+ 的 GsonComponentSerializer 输出**新版 JSON 格式**
  (`"click_event":{"action":...,"command":...}`), MC 1.7.10 只识别**旧格式**
  (`"clickEvent":{"action":...,"value":...}`) → 消息中的可点击按钮([点我查看]等)
  文字正常显示但点击无效
- **根因**: minimessage 4.26.1 的传递依赖把 adventure 全家升到 4.26.1
  (声明 4.8.1 无效, gradle 解析到 4.26.1)
- **修复**: 自写 ChatComponentSerializer (com.Lilith.FMusic.server) 输出 1.7.10 原生格式:
  - text/extra/color(小写命名色, 1.7.10 大小写不敏感)/bold/italic/underlined/strikethrough/obfuscated
  - clickEvent: run_command/open_url/change_page; **1.7.10 有 suggest_command**
      (ClickEvent.Action 枚举含 SUGGEST_COMMAND, GuiChat#mouseClicked 收到它会把内容填进输入框,
      原版 /help 就是这么做的) —— 早前误转成 run_command 导致"点我选择"变成直接执行, 已修正 (见 §31)
  - hex 颜色不支持 (1.7.10 无), 忽略
- **配色方案**: 前缀 <gold>[FMusic], 普通提示 <white>, 信息 <yellow>, 错误 <red>, 按钮 <aqua>
  (原: light_purple 前缀 + dark_green 正文; 36 个文件批量替换)
- 注意: 玩家可见文本已全部迁到 `assets/fmusic/lang` (见 §31), 不再有 message.json

## 13. netapi 内置音乐 API (网易云音乐)

- 来源: tmp/netapi-main (AllMusic 音乐 API 示范插件), 集成于 com.Lilith.FMusic.netapi
- NetiApiMain implements IMusicApi, getId() = "netapi" (与 ConfigObj 默认 defaultApi 一致 → 默认使用)
- 注册点: 服务端核心 FMusic.start() → MUSIC_APIS.put, 先于 api/ 目录加载 (外部 jar 同 id 可覆盖)
- 功能: 搜索/点歌/播放链接/歌词(含KTV逐字)/电台/歌单导入 (music.163.com)
- 加密: WEAPI (AES+rsaEncrypt) / EAPI (md5 签名) / API 三种网易云接口加密方式 (CryptoUtil)
- cookie: 复用 MusicHttpClient 的 cookie.json 持久化, 配置浏览器 cookie 后可播放 VIP 歌曲 (见 README)
- 注意: 原插件 import com.coloryr.allmusic.libs.org.apache.hc... (原版 relocate 包名) → 已改为 org.apache.hc... (编译期原包, 运行时由本项目 shadow 自动 relocate)

## 14. FMusic.cfg 与 pause_at_freeze

- **FMusic.cfg** (config/ 下) 现为正式 Forge Configuration, 存放单人游戏暂停行为配置
- **指令**: `/fmusic pause_at_freeze <true/false>` (客户端指令, ClientCommandHandler)
  - 仅在单人游戏且未开放局域网时可执行 (mc.isSingleplayer() && !integratedServer.getPublic())
  - 无参数时查询当前值; 设置后立即 Config.save() 写入 config/FMusic.cfg
  - 默认 false (保持原行为: 暂停时音乐继续播放)
- **行为**: true 时按 Esc 暂停游戏 → FMusicPlayer.frozen → alSourcePause 暂停音乐;
  恢复游戏 → 播放循环自动 alSourcePlay 恢复 (自然结束判断排除 frozen, 避免暂停时误结束)
- **/music reload**: 服务端 CommandReload 额外调用 Config.reload() 刷新 FMusic.cfg
- **debug 键** (diagnostic 开关): FMusic.cfg 新增 `debug` (默认 false),
  控制所有诊断日志 (FMusicLog, 见 §18) 是否输出; Config.synchronizeConfiguration 加载时同步
  FMusicLog.enabled, /music reload 同样刷新
- **踩坑1 (配置不保存)**: Config.save() 若复用 synchronizeConfiguration 会重新 load 并用文件旧值覆盖内存,
  且从未把新值写回 Property → 文件不变、内存丢失。save() 必须独立实现: load → get().set(内存值) → save
- **踩坑2 (恢复无声)**: 自然结束判断曾用 `state != AL_PLAYING`, 会把 PAUSED(暂停中)误判为结束
  → eof=true 时恢复瞬间终止播放并 resetSource 清空缓冲。必须用 `state == AL_STOPPED` 才算真正播完;
  且恢复游戏时应主动 alSourcePlay, 不依赖播放循环 5ms 检查
- **计时冻结 (防歌词不同步)**: FMusic.frozen 静态标志 (server core) — 客户端 FMusicPlayer.tick 在
  暂停时置 true, 恢复时置 false; PlayRuntime.time1 与 FMusicHud.lyricTick 开头检查并跳过
  → 音乐/服务端 musicNowTime/musicLessTime/歌词触发/客户端KTV计时 全部同步暂停与恢复
  (musicLessTime 冻结意味着暂停时间不计入歌曲时长, 不会提前 STOP)
- **唱片旋转动画**: picRotateTick **独立**检测 Minecraft.isGamePaused() (不依赖 pause_at_freeze,
  视觉动画总是跟随画面暂停), 游戏暂停即停转, 恢复后继续

## 15. FMusic.cfg 历史记录 (模板 Forge 配置)

- 早期版本: Config.java 不注册配置项, 文件为空时写入固定提示内容; 现已被正式 Forge Configuration 取代
  (pause_at_freeze + debug + hud_* 位置, 见第 14/16 节)
- 文件为空/不存在时写入固定提示内容:
  - server config is on ../fmusic_server
  - client config is on ./fmusic_client.json
- 双端 preInit 都会调用 Config.synchronizeConfiguration (run/server 与 run/client 各一份)

## 16. HUD 可视化配置界面 (照 PowerGoggles 复现)

- **指令**: /fmusic hudconfig (客户端指令) → DelayedGuiDisplayTicker 延迟 1 tick 打开 GUI
- **FMusicHudConfigGui** (com.Lilith.FMusic.client.gui):
  - doesGuiPauseGame=false; GUI 打开时 RenderGameOverlayEvent 不触发 (runTick 的
    currentScreen==null 分支), 故 drawScreen 里手动 FMusicCore.hudUpdate() 实时渲染 HUD
  - 每个 enable 的模块 (info/lyric/state/pic) 绘制一个红色拖拽手柄+白十字 (照
    PowerGogglesGuiHudConfig 的 10x10 手柄), 锚点 = FMusicHud.getPos(0,0,x,y,dir)
  - mouseClickMove: 鼠标坐标按 HudPosType 反推新 x/y (inversePos) → hud.setPos 实时生效
  - mouseMovedOrUp: Config.saveHudPos → 写入 config/FMusic.cfg (hud category)
- **保存**: Forge Configuration hud category 8 个键 (hud_info_x/y, hud_lyric_x/y,
  hud_state_x/y, hud_pic_x/y, 默认 -1); hasHudPos() 判定是否保存过
- **本地优先**: FMusicCore.packDo 收到服务端 HUD_DATA 时 Config.loadHudPos(obj) 用本地位置
  覆盖 x/y (删除 config 中 hud_* 键可恢复服务端配置)
- **FMusicCore.getHud() / FMusicHud.getHudPos()** 为配置界面暴露访问

## 17. 开发踩坑记录

### replace 静默失败 (hudconfig 分支丢失)

- **教训**: 用 edit/replace 修改文件后必须验证 before/after 差异, 不要盲报成功
- **案例**: 给 CommandFMusic 加 hudconfig 分支时, 匹配串写了 JS 转义 `\u00a7` 而文件里是
  实际 `§` 字符 → replace 无匹配静默跳过 → 指令永远走 else 分支显示用法提示
- **规避**: 涉及转义/Unicode 的修改优先用全量 write 重写; replace 后立即 grep 验证目标内容存在

### 新增文件漏 git add → CI 编译失败 (找不到符号)

- 现象: 本地 `gradlew build` 全绿, CI 上却报
  `MixinGuiChat.java:16: error: cannot find symbol import com.Lilith.FMusic.client.command.ClientCommandHint;`
- 根因: 本次改造新增的 `client/command/ClientCommandHint.java` 从未 `git add` (IDE 只 add 了另外 5 个新文件),
  CI 只构建**提交内容**, 于是混入类看不到它
- 规避: 提交前 `git status --porcelain` 不应有 `??` 残留 (tmp/ 除外); 想完全复现 CI 就
  `git clone . tmp/cibuild && cd tmp/cibuild && gradlew build` (本地 clone 共用同一 Gradle 缓存, 可离线)

### 构建 SSL 证书问题

- 现象: 偶发 `SSLHandshakeException: certificate_unknown` (gradle 换 JVM 后信任库不同)
- 规避: 依赖已缓存时用 `gradlew --offline` 构建绕过网络验证

### 空组件序列化 "{}" 崩服 (/music search)

- 现象: `/music search <api> <歌名>` 后服务器 tick 崩溃
  "Don't know how to turn {} into a Component" (IChatComponent$Serializer)
- 根因: MusicSearch.showSearch 发送空字符串分隔行 (sendMessage(sender, ""))
  → FMusic.side.miniMessage("") 得到空组件 → ChatComponentSerializer.writeComponent 输出 "{}"
  → MC 1.7.10 IChatComponent.Serializer 无法解析空对象 → 异常在
  ServerTickEvent → Tasks.tick 路径直接崩服 (无 try-catch 包裹)
- 修复 (两层):
  1. ChatComponentSerializer: 空组件 (first 仍为 true) 时补 "text":"", 输出 {"text":""} 而非 {}
  2. FMusicServer.parse: try-catch 兜底, 解析失败回退 ChatComponentText(input.toString()),
     防止 tick 崩服 (兜底会打印 TextComponentImpl{...} 调试串, 仅日志场景可见)
- **二次失误 ({"text":})**: 修 "{}" 时用 JS 模板字符串写引号转义出错, 先写成空字符串 ""
  → 序列化输出 {"text":} (key 有值无) → 仍解析失败, 兜底把 adventure 的 input.toString()
  调试串 (TextComponentImpl{...}) 发给玩家。正确写法: Java 源码 prop(sb, first, "text", "\"\"")
  (值是两个 " 字符) → 输出 {"text":""}。写含引号的 Java 字符串字面量时, 必须查看产物文件
  确认转义 (JS 模板字符串中的 \" 不是转义)
- 教训: 服务器 tick 路径 (runTask → Tasks.tick) 内任何异常都会崩服, parse 等边界必须防御;
  之前未触发是因为测试都在用直链 (/music test URL) 不走 search 流程


## 18. seek 系列 bug 修复 (闪开头音)

**背景**: 网易云播放为 M4A (AAC, encodeType=aac); 断流/跳转触发重新初始化时
`decoder.set(time)` seek 失效 → 从头解码 → 闪开头音

| 缺陷 | 修复 |
|---|---|
| Track.seek `frames.get(i++)` 双重自增: 只检查一半帧, seek 结果错 1-2 帧 | 改为逐帧检查 (frames.get(i)) |
| Track.seek 未命中 (time 超界) 时 currentFrame 保持 0 → 从头播放 | 未命中时 currentFrame=frames.size() 跳到末尾 (返回 -1) |
| Mp3Decoder.set: 刚构造后 framesize=-1 → (time/26)*-1 负数 seek → setLocal(负数) → Range 失效 | framesize<=0 时先 readFrame 取真实帧大小 (h.framesize) 再计算 |
| OGG/FLAC set(time) 空操作 | 保持行为 (已知限制: 跳转会从头播放) |
| 断流重连时服务器忽略 Range 返回 200 → 从头播放 | connect() 校验 local>0 && statusCode==200 抛异常, 交由上层 (不会播开头) |
| read -1 判断用 contentLength (剩余长度, 与 local 不同坐标系) | 新增 totalLength (文件总长) 字段, -1 时用 local < totalLength 判断断流 |
| joinPlayNow: PLAY(从头) 与 POS(跳转) 间隔 20 tick, 客户端有 1 秒开头播放窗口 | sendPos 与 sendMusic 同 tick 顺序发送, 客户端首帧播放前收到 POS 并 seek |

**Debug 日志**: 曾加入 FMusicPlayer/Track/Mp3Decoder 的 seek/重连/错误日志, 后按需求移除;
随后按需求重新加回 (重点覆盖网易云 M4A 点歌链路), 并修正 Track 的 Logger 引用与
java.util.logging.Logger 的 single-type-import 冲突 (改用全限定类型 org.apache.logging.log4j.Logger)
- **Debug 开关**: 所有诊断日志经 FMusicLog (客户端 client/core/FMusicLog.java) 输出,
  debug 级别, 受 config/FMusic.cfg 的 debug 键控制 (默认 false); 开启后生效,
  /music reload 会刷新。各模块保留各自的 Logger: FMusic Player (FMusicPlayer),
  FMusic Core (FMusicCore), FMusic MP4 (Track), FMusic Client (客户端主类, MP3/OGG/FLAC 解码器复用)。
  服务端诊断日志 (sendMusic/joinPlayNow/musicPlayTask/CommandTest 来源标记) 用
  FMusicServer.LOGGER.debug, 不依赖客户端开关 (log4j 默认 info 级别不输出)

### 播放中"莫名从头重播" (joinDelay 单位 bug)

- **现象**: 单人 dev 环境点歌播放, 一段时间后同一首歌从头重播 (日志出现第二次
  "收到服务端 PLAY", 无广播, 无 POS 生效)
- **根因**: SideForge.runTask(run, delay) 的 delay 是 **tick** 语义 (Tasks 每 ServerTick 递减),
  而 joinDelay 默认/配置值 1000 被当作毫秒 → 实际 **1000 tick = 50 秒**。
  登录时 PlayerLoggedInEvent → joinPlay 排队的 joinPlayNow 在 50 秒后才执行,
  若玩家在这期间点歌, 执行时 nowPlayMusic 非空 → 重发 PLAY; 且 PLAY+POS 同批到达时
  客户端 nowTask 尚未弹出, POS 被 setTime 直接丢弃 → 从头播放
- **修复** (三层):
  1. 服务端 joinPlayNow: PlayMusic.containNowPlay(player1) 为 true (已在收听) 时跳过同步
     (新玩家/掉线重连不在集合, 不受影响)
  2. 客户端 FMusicPlayer: 新增 pendingTime, POS 在 nowTask==null 时缓存,
     任务弹出时应用 (任何 PLAY+POS 竞态都能正确跳转); closePlayer 时清空
  3. joinDelay 默认 1000 → 40 (tick, = 2 秒), 并同步修改用户已保存的
     run/client/fmusic_server/config.json 与 run/server/fmusic_server/config.json
- **诊断日志保留**: 服务端 sendMusic 两个重载打 [sendMusic] 定向/广播来源日志,
  joinPlayNow 打 [joinPlayNow] 触发日志, 便于日后定位重复发送来源

## 19. 已知未解问题

### 播放中途"卡开头音" (低优先级, 难修)

- 现象: 单人游戏放歌 (M4A/网易云) 播放中途偶发短暂播放文件开头音频后跳回断点
- 已修复相关: 服务端"播放中途莫名从头重播" (登录 50 秒后 joinPlayNow 重发 PLAY) 已在 §18 修复;
  本节的"卡开头音"是 seek 后闪一下开头, 与完整重播不同, 仍偶发
- 剩余嫌疑: 客户端源失效 (alIsSource=false → reload → 从头连接再 seek)、断流重连时服务器对
  Range 的响应行为 (200 全量已加防护拒绝)、OpenAL 源被 MC 声音系统重建/paulscode 干预
- 状态: 已加 Range 200 防护与 seek 修复后仍偶发, 根因未完全锁定, 标记为低优先级已知问题

## 20. 注意事项 / 待办

- 信道/配置/资源域名已全面改为 fmusic 命名 → **与原版 AllMusic 客户端/服务端不互通** (如需互通: 改回 fmusic:channel → allmusic:channel, fmusic_server/ → allmusic_server/)
- mixins.allmusic_client.json 原配置未复制 (两个声音 mixin 已并入 mixins.FMusic.json, 重复配置会导致重复应用)
- 运行时配置文件名 fmusic_client.json (客户端核心) / 目录 fmusic_server/ (服务端核心)
- mcmod.info 描述仍是模板示例文案, 可更新

## 21. 内置音乐 API 扩展源 (QQMusic / Kugou) 与 B站点歌

### 来源与集成方式 (均以源码集成, release jar 不可行: 原版 jar 依赖 com.coloryr.allmusic.* 包名, 与本模组 com.Lilith.FMusic.* 不兼容)

- **QQMusic** (AllMusic_QQMusic-master, ds.haaa, 5 类) → `com.Lilith.FMusic.server.api.qqmusic`
- **Kugou** (AllMusic_Kugou-master, ds.haaa, 6 类) → `com.Lilith.FMusic.server.api.kugou`
- **BiliMusicBridge** (BiliMusicBridge-master, common 模块, 32 类) → `com.Lilith.FMusic.server.bili`
- 适配: package/import 机械替换 + 少量签名适配 (coloryr → com.Lilith.FMusic / libs.org.apache.hc → org.apache.hc / AllMusic. → FMusic.)
- IMusicApi 接口签名与原版一致, SongInfoObj/LyricSave 等类完全兼容 → 适配零成本
- 注册: FMusic.start() 中 netapi → qqmusic → kugou 顺序注册进 MUSIC_APIS, api/ 目录外部 jar 后加载可覆盖内置
- **切换音源**: fmusic_server/config.json 的 `defaultApi` (netapi/qqmusic/kugou), /music reload 生效

### B站点歌 (BiliMusicBridge 移植, 不是音乐源)

- 监听直播间弹幕 "点歌XXX" → 默认音乐源搜索第一首 → 入队
- AllMusicBridge 反射层重写为类型化直接调用 (FMusicApi/PlayMusic.addTask/BanSave/FMusic.side.onMusicAdd)
- PluginSettings YAML → Gson (模组无 snakeyaml); 配置 fmusic_server/bili/config.json (room-id 填直播间号)
- /bilimusic 命令 (status/reload/reconnect/request/help); /music reload 一并重载; 生命周期挂 FMusic.start/stop

### QQ 音乐直链解析与 /music <api> 用法

- getMusicId 正则: `songmid=<mid>` 参数 / `songid=<数字>` 参数 (SONGID_PARAM, 如 i.y.qq.com/v8/playsong.html?songid=xxx) /
  `/song/<mid>` 与 `/songDetail/<mid>` 路径 (SONG_PATH) / 纯 mid / 纯数字 ID
- checkId 全串匹配: 数字 1-20 位或字母数字 10-32 位; 无法解析时返回原 arg → "请输入歌曲数字ID"
- **/music <api> <id|url>** (CommandEX): 已注册音源名 (qqmusic/kugou/netapi, Tab 补全显示) 作为前缀,
  不依赖 defaultAddMusic 配置 (defaultAddMusic=1 时原本会被当搜索词), 不走搜索流程直接解析入队
- 酷狗注册 id 为 `kugou` (不是 kugoumusic)

### cookie 文件独立 (前缀命名, 网易云不变)

- 网易云 netapi: fmusic_server/cookie.json (原有, 不变)
- QQMusic: fmusic_server/QQMusic_cookie.json (不存在自动新建空列表 [])
- Kugou: fmusic_server/Kugou_cookie.json (不存在自动新建空列表 [])
- B站点歌: fmusic_server/bili/cookie.json (bili 子目录内, 无前缀)
- 读取: 各 HttpClient 的 ownCookies() 懒加载 + 文件修改时间戳缓存, 始终优先独立文件 (不回退共享)
- 重载: /music reload → FMusic.init → clearCookieCache() (KugouHttpClient/QQMusicHttpClient) 清缓存

### shadow relocate 位置 (已知)

- **产物 jar 中 shadow 依赖位于 `com/Lilith/FMusic/shadow/...`** (如 com/Lilith/FMusic/shadow/org/apache/hc/...)
- 机制: gradle.properties `relocateShadowedDependencies=true` → gtnhconvention 按 `modGroup` (com.Lilith.FMusic)
  自动生成 relocate 前缀 `com.Lilith.FMusic.shadow`
- **build.gradle.kts 没有显式 relocate 配置**: 源码直接写原包名 (org.apache.hc 等), 构建时重写字节码

### 注意

- BiliMusicBridge Cookie 仅用于弹幕发送与部分接口鉴权; 收听直播弹幕点歌不需要 Cookie
- 三来源许可证: QQMusic/Kugou GPL-3.0 (同 AllMusic); BiliMusicBridge MIT

## 22. 本地化体系 (zh_CN / en_US lang)

### 机制
- 语言文件: `src/main/resources/assets/fmusic/lang/zh_CN.lang` + `en_US.lang`
  (MC 1.7.10 命名 zh_CN/en_US; 客户端按游戏语言加载, 服务端(单人集成服务器)跟随客户端语言,
  dedicated 服务器为 en_US)
- 代码使用: `net.minecraft.util.StatCollector.translateToLocal("key")` /
  `translateToLocalFormatted("key", args)` (%s 占位)
- 找不到 key 时 MC 返回 key 原文 (不会崩溃)

### key 分类
| 前缀 | 内容 |
|---|---|
| fmusic.player.* | 播放器反馈消息 |
| fmusic.core.img_error | 图片解析错误 |
| fmusic.cmd.* | 客户端 /fmusic 与命令反馈 |
| bili.cmd.* | B站点歌命令反馈 (status/reload/request/help) |
| fmusic.bili.* | B站前缀/听众名 |
| fmusic.api.* | API fallback 文本 (未知歌曲/歌手/专辑名/歌单提示) |
| fmusic.log.player.* | 客户端播放器/解码器 debug 日志 |
| fmusic.log.kugou.* / fmusic.log.qq.* | 酷狗/QQ API 日志 |
| fmusic.log.bili.* | B站点歌日志 |
| fmusic.log.netapi.* | 网易云 API 日志 |
| fmusic.log.core.* | 服务端核心日志 (配置/线程/发送) |
| fmusic.log.server.* | 服务端 debug 标签 ([sendMusic]/[joinPlayNow]...) |
| fmusic.ui.* / fmusic.cfg.* | HUD 配置界面提示 / FMusic.cfg 注释 |

### 范围与取舍
- 已提取: 全部用户可见消息 + 命令反馈 + 新增模块日志 + 客户端日志 + netapi + 服务端核心日志
- **已迁移 (2026-10, 见 §31)**: objs/message 的消息模板与 message.json 已全部移除;
  消息改为 `Msg`(i18n key + 有序参数), 服务端只发 translate 组件, 客户端按自己的语言渲染;
  服务端自身渲染的场景 (HUD 数据组装/日志) 用 `Msg#resolve()` = 服务端语言 (dedicated 恒英文)
- **未提取 (待办)**: Kugou/QQ 的少量复杂多行日志 (含敏感信息处理逻辑: 不打印可转发凭据等),
  约 40 条, 处理需谨慎保持安全逻辑

## 23. 投票序列移植 (AllMusic 4.2.0 126a32ab)

### 内容 (从 tmp/AllMusic commit 126a32ab "投票序列" 移植)
- **/music agree 同意当前投票** (CommandAgree): 投票发起后其他玩家用 /music agree 或点击按钮同意
- **VoteItem 投票序列** (server/core/music/VoteItem.java): VoteType NEXT/PUSH, 队列 voteList + 当前 vote
- PlayMusic 重构: votePlayer/pushPlayer Set → voteList(Queue)/vote; startVote(VoteItem) 入队;
  doVote() 执行 (NEXT=切歌 musicLessTime=0, PUSH=移到队首); removeVote(name,type)/nextVote();
  getMusic(id,api) 查播放列表; 新增 haveVote
- PlayRuntime: time3 每 tick 处理当前投票 (超时 sendVoteInfo/达标 doVote),
  无投票时 nextVote 出队并广播投票邀请 (bq/bq1/bq2 + /music agree 按钮);
  clear() 歌曲结束终止 NEXT 投票 (vote.cancel1); getMiniVote 用 vote.minVote
- 配置迁移: ConfigObj 的 maxPlayList/maxPlayerList/minVote/voteTime 移到
  limit.maxPlayList/limit.maxPlayerList + vote.minVote/voteTime/voteListSize (VoteObj);
  configVersion 401→402, messageVersion 400→401
- 消息对象: VoteObj 删 voteDone/err2 加 next/err4/err5/cancel1/list;
  PushObj 删 agree/bqAgree/arAgree/timeOut/idErr/err2 加 cancel1/err4/err5;
  HelpNormalObj 加 agree (注意上游 init 有 bug: join= 应为 agree=, 已修正)
- CommandVote/CommandPush 重写为 VoteItem 模型; CommandEX 注册 agree;
  CommandHelp 加 agree 行; CommandBan 用 getId; SongInfoObj 加 getId() 别名 (getID 保留兼容)
- 用户配置文件已同步: config.json (limit/vote 块); message.json 已于 §31 移除

### 说明
- **IMusicApi 未升级到 4.2.0 接口** (search(String[]) 单参 + reload/command/tab):
  API 集成在模组内, 无外部插件机制调用新方法, 保持旧接口 (search(String[], boolean))
  避免改动 netapi/Kugou/QQ 集成代码与其本地化; tmp 三个 API 的 4.2.0 适配 commit
  仅接口相关 (无功能修复), 不回同步
- 上游时间线: 126a32ab (4.2.0 投票序列) 之后为 ee612df2 音乐API更新接口 / e9c0efa6 缺失的语言

## 24. 对外 API (com.Lilith.FMusic.api)

- **目的**: 让其他模组调用点歌/搜索/投票/播放控制, 无需了解内部实现
- **结构**:
  - `api/FMusicApi.java`: 静态入口 (约 30 个方法), 内部委托到 PlayMusic/PlayRuntime/VoteItem/BanSave 等
  - `api/AddResult.java`: 点歌结果 (ok/status/message/song), Status 枚举 13 种失败原因
  - `api/SearchResult.java` / `api/NowPlaying.java` / `api/VoteInfo.java`: 只读 DTO
- **点歌链路** (addMusic): 判断 isRun → 查音源 → SaveTask 后台线程 → getMusicId(链接/短ID 解析)
  → 校验(列表未满/未禁/不重复/玩家限额/未禁/有接收玩家) → getMusic(网络) → MusicAddEvent
  → PlayMusic.addTask 入队 → 回调 AddResult
- **同步/异步**: 异步版 (callback) 在 SaveTask/独立线程执行网络请求, 回调在后台线程;
  Sync 版 (addMusicSync/searchSync) 阻塞调用线程, 文档注明不要在服务端主线程调用
- **直链**: playUrl/playUrlAll 走 side.sendMusic (即时播放, 不入队) —— 与上游一致:
  队列播放依赖音源返回的时长, 上游 PlayMusic 也无 obj.url 入队链路 (PlayerAddMusicObj.url 无消费者)
- **设计取舍**: 不暴露内部类型 (SongInfoObj/VoteItem/IMusicApi) 给调用方;
  不依赖客户端类; 事件类保持 server.event.MusicAddEvent/MusicPlayEvent 供拦截
- **文档**: docs/api.md (引入方式/快速开始/调用流程/API 参考/返回类型/线程模型/完整示例/FAQ)

## 25. QQ / 酷狗 API 审查记录

### 已修复
- **[AllMusic3] 前缀残留** → 日志前缀改 `[FMusic]` (KugouHttpClient/QQMusicHttpClient 的 log 方法);
  线程名 `AllMusic_*_setList` → `FMusic_*_setList`
- **API 日志开关无入口**: `KugouSong.debug`/`QQSong.debug` 硬编码 false 且无配置项 →
  kugou 16 + qq 14 处日志(含错误诊断)永不输出。已接入
  `FMusicServer.LOGGER.isDebugEnabled()` (log4j 配置/JVM 参数可开, 默认 info 级不输出)

### 已修复: QQ 侧对齐酷狗 (缓存 / 去重请求 / 时长兜底)
- **去掉点歌时的重复播放地址请求**: `QQMusicApiMain.getMusic` 原先调用 `QQMusicClient.getPlayUrl(song)`
  仅做空校验, 而 `SongInfoObj.playerUrl` 无 setter(永远 null) → 播放时 PlayRuntime 又请求一次,
  等于每次点歌 2 次 vkey 请求。现改为只构造元数据 (与酷狗注释所述行为一致), 播放地址由核心在
  真正开始播放时获取一次
- **新增缓存机制** (对齐 KugouClient): `CACHE` 歌曲信息(按 songmid) / `PLAY_URL_CACHE` 播放地址
  (TTL 20 秒, 过期即失效重新请求) / `PLAY_LOCKS` 同一首歌并发请求去重(putIfAbsent + double-check + finally remove)
- **时长兜底** (对齐 KugouSong.parseDuration): QQSong 新增 `durationMs` 归一化字段,
  先取毫秒字段(TimeLength/timelength/time_length/duration_ms/DurationMs), 再取秒字段(Duration/duration/interval),
  大于 100000 视为已是毫秒; `lengthMs()` 优先返回 `durationMs` (仍兼容 interval)
  → 修复"详情接口缺 interval 时 length=0, 被 PlayRuntime 判为无法播放而跳过"的问题
- **补 checkId 校验** (与酷狗一致), 新增 lang key `fmusic.log.qq.invalid_id` (zh/en 已补)

**行为变化**: VIP/无权限等"播放地址不可用"的情况, 提示时机会从「点歌时失败」变为
「播放时由核心广播无法播放并移除该曲」(`musicPlay.emptyCanPlay`) —— 与酷狗行为一致。
### 别名(原曲)解析修复 + VIP 提示 (2026-08 用户反馈)
- **歌名显示问题根因**: `KugouSong.fromSearchItem` 把 `OriSongName`(原曲名) 当作歌名兜底,
  而 `SongName` 缺失时(外文原曲/翻唱) 会把原曲名显示成歌名; 同时 KugouSong/QQSong 都没有 alia 字段,
  `SongInfoObj` 的 Alia 一直传 null → 消息里别名位为空 (`|  |`)
- **修复**: KugouSong 新增 `alia` 字段, `OriSongName/ori_song_name/alias` 归入 alia (name 不再用原曲名);
  QQSong 新增 `alia`, 取 `subtitle/title_extension`; 两侧 `getMusic` 均把 alia 传入 SongInfoObj
- **VIP 无法播放**: `Kugou_cookie.json`/`QQMusic_cookie.json` 为空(独立 cookie 文件, 需各自配置) →
  VIP/付费歌曲拿不到播放地址, 属预期行为(消息提示"可能该歌曲为VIP歌曲")。已加启动日志提示:
  两个 ApiMain 构造时若 `hasOwnCookie()` 为 false 则输出 `fmusic.log.*.cookie_missing`
### 酷狗内置默认设备标识 (匿名请求兜底, 2026-08)
- **需求**: 默认值不写入 cookie 文件, 而是内置在代码里, cookie 未填时 fallback
- **实现**: `KugouHttpClient` 新增 `DEFAULT_KG_MID` / `DEFAULT_KG_DFID` 常量(32 位),
  `getMid()`/`getDfid()` 在 `firstCookie(...)` 为空时返回内置常量 (原先返回占位符 `-`)
- **配套修复**: `KugouClient` Android 播放参数里硬编码的 `uuid = "-"` 改为 `uuid = mid`
  (与搜索/网页路径的第 154/459 行保持一致)
- **效果**: Android 匿名播放路径不再被 `if ("-".equals(mid)) return null;` 直接跳过,
  代码里本来就有"未找到 KugooID 将按匿名账号请求"的匿名分支, 现在可达 → 免费歌曲成功率提升;
  VIP/付费歌曲仍需账号 Cookie (启动日志 `fmusic.log.kugou.cookie_missing` 会提示)
- **范围**: 仅酷狗。QQ(游客模式 + guid 默认值)、网易云(匿名 cookie 自动获取) 未改动
- **更换内置值**: 直接改 `KugouHttpClient.DEFAULT_KG_MID` / `DEFAULT_KG_DFID` 两行常量
### 酷狗消息显示数字 ID (而非 32 位 hash)
- **现象**: 酷狗点歌后消息显示 `正在解析歌曲02D3436CAF1E96BEE00EF53DC6D14269`、
  `无法播放歌曲02D343...可能该歌曲为VIP歌曲`; 而网易云等显示的是数字 ID
- **根因**: `SongInfoObj.id` 在酷狗是 **32 位 hash**(酷狗播放/歌词接口必需), 而消息模板
  `%music_id%` 直接取该字段; 网易云的 id 本身就是数字 → 看起来"只有酷狗不正常"
- **修复** (不改 id 语义, 零风险):
  1. `SongInfoObj` 新增 `displayId` 字段 + `getDisplayId()` (未设置时回退 `id`) + `setDisplayId()`
  2. `KugouApiMain.getMusic` 用 `setDisplayId(audio_id -> album_audio_id -> hash)` 填数字 ID
  3. `PlayRuntime.displayName()` 改用 `getDisplayId()`; `PlayMusic.addMusic` 两条提示
     (解析中/解析失败) 不再显示音源内部标识, 改为 `…`
- **效果**: 「无法播放歌曲**昔涟 (329062147)**可能该歌曲为VIP歌曲」;
  「正在解析歌曲…」; 解析成功后仍由「音乐列表添加<歌名> | <歌手> | <专辑>」展示歌名
- **未动 QQ/网易云**: 它们的 `displayId` 为空 → `getDisplayId()` 回退原 `id`, 行为不变
- 注: QQ 的 id 实际是 songmid(字母数字, 非纯数字); 如需与网易云完全一致可给 QQ 也设 displayId
### 已验证无问题
- IMusicApi 9 个方法实现完整; HTTP 资源: QQ try-with-resources + EntityUtils.consume,
  酷狗 HttpURLConnection finally disconnect, read() 关闭流
- 搜索参数语义: `/music searchapi <api> <词>` 的 newArgs 保留 api 名 + isDefault=false +
  joinKeyword 从 index 1 起 → 正确跳过 api 名
- `setList` 的 isUpdate 有 finally 重置 (isBusy 不会卡 true)
- 本地化 83 个 key 全部有定义, %s 占位与传参完全匹配
- 并发: 静态集合用 ConcurrentHashMap; isUpdate volatile; checkId 语义合理

## 26. 代码风格约定: 避免全限定类名

- **规则**: 代码体内引用类一律用 `import` + 短类名, 不写全限定路径
  - ✅ `FMusicServer.LOGGER.isDebugEnabled()`
  - ❌ `com.Lilith.FMusic.server.FMusicServer.LOGGER.isDebugEnabled()`
- 已统一: FMusicApi(HudSave) / 主类(CommonProxy) / server core FMusic(NetiApiMain, QQMusicApiMain,
  KugouApiMain, BiliMusicBridge, KugouHttpClient, QQMusicHttpClient) / KugouApiMain & QQMusicApiMain(LyricItemObj) /
  KugouHttpClient & QQMusicHttpClient(FMusicServer, HttpUriRequestBase, HttpMessage) /
  BiliCommand & FMusicServer(ChatComponentText) / FMusicServer(BiliCommand) / CommandReload(BiliMusicBridge)
- **必须保留全限定的例外 (同名类冲突, Java 无别名语法)**:
  - `Track.java`: `org.apache.logging.log4j.Logger` (同文件已有 `java.util.logging.Logger`)
  - `NetiApiMain.java`: `com.Lilith.FMusic.server.core.objs.music.TrialInfoObj`
    (同文件已有 `com.Lilith.FMusic.netapi.obj.music.trialinfo.TrialInfoObj`)
  - `SBR.java`: `com.Lilith.FMusic.client.core.player.decoder.m4a.aac.syntax.Constants` (与另一个 Constants 同名)
- 注意: 批量脚本若"先加 import 再全局替换", 会把刚插入的 import 行里的包路径也替换掉 →
  正确顺序是"先替换代码体, 再补 import"

## 27. 酷狗播放链路重做: 免签名移动端接口 (2026-08)

### 现象与根因

- **现象**: 酷狗音源"完全无法用", 连非 VIP 的免费歌曲也拿不到播放地址
- **实测根因**: 原实现的三条链路都已被酷狗风控:
  - `gateway.kugou.com/v5/url` (Android + playKey/androidSignature) → `errcode=20018 / 20028`
  - `wwwapi.kugou.com/yy/index.php?r=play/getdata` (Web 详情) → `err_code=30020`, `data` 只剩
    `SSA-CODE/SSA-HMID/is_publish/privilege`
  - `wwwapi.kugou.com/play/songinfo` (网页会员) 需要带 token 的登录 Cookie, 无 Cookie 必然跳过
- **可用链路**: 移动端免签名接口 `https://m.kugou.com/app/i/getSongInfo.php`
  - `key = md5(小写 hash + "kgcloudv2")` (**唯一**需要的"签名", 无 Cookie 依赖)
  - 实测免费歌 `status=1`, 返回 `url`(含 `/full/` 完整音频) + `backup_url` 列表;
    VIP/付费歌 `status=0` 且 `url` 为空 → 仍需账号 Cookie
- **参考实现**: D:\work\kugou_share_parser.py (用户提供, 验证可用), 本轮按它移植

### 降级链顺序 (与参考脚本一致)

1. `requestMobilePlay` — 移动端免签名接口 (**新增, 放在首位**)
2. `requestWebVipPlay` — `wwwapi.kugou.com/play/songinfo` + webSignature (需登录 Cookie)
3. `requestAndroidPlay` — `gateway.kugou.com/v5/url` + playKey/androidSignature
4. `getWebDetail` — `yy/index.php?r=play/getdata` (兼容兜底)

每一步都要求 `isUsablePlayUrl` (URL 可信且不是 trial 片段), 否则继续降级。

### 代码改动

| 文件 | 改动 |
|---|---|
| `KugouCrypto` | 新增 `MOBILE_RAW_SALT = "kgcloudv2"` 与 `rawPlayKey(hash) = md5(lower(hash)+salt)` |
| `KugouHttpClient` | 新增 `MOBILE_SONGINFO_URL`/`MIXSONG_URL` 常量、`MOBILE_UA`、`getMobilePlay(params)`/`executeMobile` (移动端头: iPhone UA + Referer m.kugou.com)、`getPage(url)`/`executePage` (分享页, connect 5s/read 8s) |
| `KugouSong` | `parseDuration` 改用 `normalizeDuration` (0<v<10000 视为秒 ×1000); 新增 `fromSmartyItem` (分享页条目)、`bestPlayUrl` (在 url/backup_url 中优先 /full/); `fromDetail` 封面改为优先 `album_img` 而非歌手头像 `imgUrl` |
| `KugouClient` | 新增 `requestMobilePlay` (降级链首位)、`probeMobile` (只有 hash 时探测元数据+播放地址并写入缓存)、`resolveShareLink`/`requestSharePage` (分享页 `dataFromSmarty` 解析, 成功与失败都进 `SHARE_CACHE`); `getSong` 在缓存无元数据时走移动端探测 |
| `KugouApiMain` | `getMusicId` 新增 `/share/xxx.html`、`/mixsong/xxx.html`、`encode_album_audio_id` 与 `#fragment` 识别 → 抓分享页解析出 hash |
| lang | zh_CN/en_US 各新增 9 个 key (mobile_* / page_fail / share_*) |

### 请求次数

- 搜索点歌: `getMusic` 命中搜索缓存(0 次请求) + `getPlayUrl` 移动端 1 次 = **1 次**
- 分享链接点歌: 分享页 1 次 + 移动端 1 次 = **2 次**
- 只给 32 位 hash: `getSong` 探测即移动端 1 次, 播放地址同时写入 `PLAY_URL_CACHE`(TTL 20s)
  → 随后的 `getPlayUrl` 直接命中 = **1 次**

### 复现与验证 (临时脚本保留在 tmp/tmp, 不清理)

用 Python 精确复刻 Java 的参数与正则, 直接请求真实接口:

| 脚本 | 用途 | 结论 |
|---|---|---|
| `tmp/tmp/verify_mobile.py` | 移动端接口原始响应 | 免费歌返回 `url`/`backup_url`/`timeLength` |
| `tmp/tmp/verify_mobile_scan.py` | 5 个关键词 × 6 首逐首探测 | `privilege=0/pay_type=0` → `status=1` + URL; `pay_type=3` → `url` 空 |
| `tmp/tmp/verify_play.py` | 分享页解析出的 hash 再取播放地址 | 两条分享链接都可拿到 `/full/` mp3 |
| `tmp/tmp/verify_share4.py` | 分享页正则 + 解析 (与 Java 逐行等价) | 两条样例链接解析出 hash/歌名/歌手/时长 |

样例结果:

- `https://www.kugou.com/share/5l2Dy46BfV3.html?id=5l2Dy46BfV3#1rm21af4`
  → hash `E255C7511AED08294D531664B0BE6805`, 《中华人民共和国国歌》, 时长 49528ms
- `https://www.kugou.com/mixsong/dd557977.html`
  → hash `02D3436CAF1E96BEE00EF53DC6D14269`, 《昔涟》, 张韶涵、HOYO-MiX, 时长 186000ms
- 移动端成功响应: `timeLength=299` (**秒**) 而 `extra.128timelength=299000` (毫秒)
  → 这正是 `normalizeDuration` 必须存在的原因 (旧代码会把 299 秒当成 299 毫秒)

### 已知取舍 / 未做

- 分享页解析要在调用线程上发起一次 HTTP: `/music add kugou <分享链接>` 时该线程是服务端命令线程。
  已把超时收紧到 connect 5s / read 8s, 并把结果(含失败)缓存进 `SHARE_CACHE`, 同一条链接只抓一次;
  实测传输本身约数百毫秒。
- 参考脚本的 `enrich_album` (专辑名兜底: 网页详情 → 关键词搜索) **未移植**, 移动端不返回专辑名时
  仍显示 `fmusic.api.kugou.album` 占位文本。
- 酷狗/QQ 仍约有 55 处硬编码中文日志未走 `translateToLocal` (本轮新增日志已全部本地化)。

## 28. 专用服务器崩溃: @SidedProxy 的 serverSide 必须写全限定名 (2026-09)

- **现象**: CI 的 `runServer` 在 CONSTRUCTING → PREINITIALIZATION 阶段致命失败:
  `ClassNotFoundException: CommonProxy`, 状态表显示 `FMusic` 为 `UE` (Errored)
  报错上下文: `An error occured trying to load a proxy into {serverSide=CommonProxy, clientSide=com.Lilith.FMusic.ClientProxy}`
- **根因**: `FMusic.java` 的 `@SidedProxy(clientSide = "com.Lilith.FMusic.ClientProxy", serverSide = "CommonProxy")`
  里 serverSide **没写包名**。FML 的 `ProxyInjector.inject` 是 `Class.forName(proxyClassName)`
  (单参版本, 见堆栈 `ProxyInjector.java:59` → `Class.forName0`), 不做包名补全, 因此 `"CommonProxy"` 必然 CNFE。
- **为什么之前没暴露**: 客户端侧本来就是全限定名, 开发/联机测试跑的都是 `clientSide`;
  只有 **dedicated server** 才会去加载 `serverSide`。
  (另外 spotless 会删掉同包下冗余的 `import com.Lilith.FMusic.CommonProxy;`, 这行 import 与注解无关, 不是原因)
- **修复**: `serverSide = "com.Lilith.FMusic.CommonProxy"` (一行)
- **验证**: 本地 `gradlew runServer` 实测通过 — `Forge Mod Loader has successfully loaded 18 mods` →
  `Done (2.457s)!` → `[FMusic]Started - 4.0.0`, netapi/qqmusic/kugou 三个内置音源全部注册,
  `fmusic_task` / `fMusic_play` / `fmusic_search` 线程与数据库线程均启动
- **教训**: 1.7.10 的 `@SidedProxy` 两个字符串都必须写全限定名; 改远端/新增 CI 的 dedicated server 任务时,
  不能只看客户端能启动就认为代理配置正确

## 29. 服务器启动崩溃: httpclient5 5.6 在旧版 Java 8 上的链接错误 (2026-10)

### 现象

```
Description: Exception in server tick loop
cpw.mods.fml.common.LoaderException: java.lang.NoClassDefFoundError:
    Could not initialize class com.Lilith.FMusic.shadow.org.apache.hc.client5.http.impl.io.DefaultHttpClientConnectionOperator
  at cpw.mods.fml.common.LoadController.transition(LoadController.java:163)
  at cpw.mods.fml.common.Loader.serverStarted(Loader.java:803)
Caused by: ... at com.Lilith.FMusic.server.core.music.MusicHttpClient.init(MusicHttpClient.java:41)
                at com.Lilith.FMusic.server.core.FMusic.start(FMusic.java:278)
                at com.Lilith.FMusic.server.FMusicServer.onServerStarted(FMusicServer.java:65)
```

### 根因

- `httpclient5 5.6.x` 的 `DefaultHttpClientConnectionOperator.<clinit>` 无条件引用
  `jdk.net.ExtendedSocketOptions.TCP_KEEPIDLE / TCP_KEEPINTERVAL / TCP_KEEPCOUNT`;
  `httpcore5 5.4.x` 的 `ReflectionUtils` 也有同样引用。
- 这些字段**在旧版 Java 8 上不存在**(报告里是 `1.8.0_51`; 较新的 8u492 已包含) →
  `<clinit>` 首次执行抛 `NoSuchFieldError: TCP_KEEPIDLE`, 之后整个 JVM 里任何触碰该类/字段的代码
  都变成 `NoClassDefFoundError: Could not initialize class ...`。
- 客户端侧 `FMusicCore.init()` 会先踩到同样的坑 (它自己 new 了一个 HttpClient), 服务器只是第二个受害者;
  两条崩溃报告 (2026-10-01 客户端 HUD NPE / 2026-10-02 服务器启动失败) 其实是**同一个根因**。
- **为什么 CI / 本地没发现**: Linux + 新版 JDK (8u492 / 17~25) 上该字段存在; 只有 Windows + 旧 8u 才炸。
  报告头部的 `Could not initialize class` 只是二次失败, 真实首因在日志正文里
  (`FMusic client init failed ... NoSuchFieldError: TCP_KEEPIDLE`)。

### 复现方法 (没有 8u51 也能验证这类 Java 版本链接错误)

用 `-Xbootclasspath/p:` 前置一个**删掉了 TCP_KEEP\* 字段**的 `jdk.net.ExtendedSocketOptions` 桩类,
在 Java 8 上跑探针即可精确复现 (脚本保留在 `tmp/tmp/hc5probe/`, 不清理):

```powershell
# 桩: tmp/tmp/hc5probe/jdk/net/ExtendedSocketOptions.java (只留 SO_FLOW_SLA)
javac jdk/net/ExtendedSocketOptions.java; jar cf oldjdk8-stub.jar jdk/net/ExtendedSocketOptions.class
# 探针: 用影子包名直接 build 一个 HttpClient
java -Xbootclasspath/p:oldjdk8-stub.jar -cp "<probe>;FMusic-<ver>.jar" Hc5Probe
```

- 旧 jar (5.6.1): `RESULT=FAIL java.lang.NoSuchFieldError: TCP_KEEPIDLE`
  `at ...DefaultHttpClientConnectionOperator.<clinit>(...:87)` —— 与玩家报告逐帧一致
- 新 jar (5.5):   `RESULT=OK class=...InternalHttpClient`

### 修复

| 位置 | 改动 |
|---|---|
| `build.gradle.kts` | `httpclient5:5.6.1 → 5.5`, `httpcore5:5.4.2 → 5.3.6`, `httpcore5-h2:5.4.2 → 5.3.6` |
| `MusicHttpClient` | `init()` 的 `catch (Exception)` 改为 `catch (Throwable)` 并记录 (`client = null`): `LinkageError` 是 `Error` 不是 `Exception`, 原来会一路冒到 FML 的 `serverStarted` 事件把服务器打崩; 新增 `isReady()` |
| `NetApiHttpClient.get/post` | 入口判 `MusicHttpClient.isReady()`, 未就绪直接返回 null |
| `QQMusicHttpClient.execute` / `KugouHttpClient.execute` | 同上判空 |

快速体检 (扫影子 jar 内所有类是否引用 `jdk/net/`): 旧 jar **2 处**
(`DefaultHttpClientConnectionOperator`, `ReflectionUtils`) → 新 jar **0 处**。

### 验证记录

- `gradlew build` (HC5 5.5): BUILD SUCCESSFUL (含 spotlessCheck / checkstyleMain)
- Java 8 + 旧 JDK 桩: `Hc5Probe` FAIL → OK; `Hc5HttpProbe` 真实请求 `HTTP=200 bodyLen=3458` + `HTTPPROBE=OK`
- `gradlew runServer` 回归: `Forge Mod Loader has successfully loaded 18 mods` → `Done (3.629s)!` →
  netapi/qqmusic/kugou 三个 API 全部注册 → `[FMusic]Started - 4.0.0`

### 教训

- 阴影依赖的版本不能只看 API 兼容: 1.7.10 玩家可能跑很旧的 8u, 依赖里任何 `jdk.net.*` / Java 9+ API
  引用都会变成"整个游戏起不来"的链接错误。
- 初始化外部依赖必须 `catch (Throwable)`: `NoClassDefFoundError` / `NoSuchFieldError` / `ExceptionInInitializerError`
  都是 `Error`; 只 catch `Exception` 会让"依赖坏了"升级成"服务器启动崩溃"。
- 这类报告要看日志正文里的**第一次失败**, 报告头部的 `Could not initialize class` 只是二次失败。

## 30. Tab 补全退化为"从列表首项开始轮换": 候选必须按输入词过滤 (2026-10)

### 现象

聊天栏输入 `/music` 后用 Tab 补全, 已输入的前缀被**整张指令表的第一项覆盖**:
`/music se` + Tab → 变成 `/music stop`, 再按 Tab 就在 `stop / help / list / vote ...` 之间逐个轮换,
而不是补全成 `search`。`/music hud` + Tab 同样变 `stop` (前缀完全不参与匹配)。

### 根因

1.7.10 的补全链路 (源码 `build/rfg/minecraft-src/java/net/minecraft/client/gui/GuiChat.java`):

1. `func_146404_p_()`: 按 Tab → `func_146405_a()` 发 `C14PacketTabComplete`, 同时清空候选表并返回
   (首次按 Tab 客户端自己不会改输入框)
2. 服务端 `NetHandlerPlayServer#processTabComplete` → `MinecraftServer#getPossibleCompletions`
   → `CommandHandler#getPossibleCommands` → `CommandForge#addTabCompletionOptions` → `CommandEX#getTabList`
3. 回包交给 `GuiChat#func_146406_a(String[])`:
   `s2 = StringUtils.getCommonPrefix(服务端列表)`; 只有 **`s2` 非空且与当前词不同** 才写回 `s2` (自动补全),
   否则置 `field_146417_i = true` 并调 `func_146404_p_()`, **从候选表第 0 项开始写并逐个轮换**。

`CommandEX#getTabList` 当时把 `normal + admin + MUSIC_APIS` 全表直接返回 (`arg.length <= 1` 分支),
子指令的 `command.tab(...)` 返回值也没过滤 → `getCommonPrefix(全表)` 恒为 `""` → 必然走第 3 步的轮换分支,
于是"列表第一项"被写进输入框。列表顺序是 `HashMap.keySet()`, 所以首项是 `stop` 这种与输入毫无关系的指令。

### 修复

| 位置 | 改动 |
|---|---|
| `Function` (新增) | `filterStartsWith(list, prefix)`: 忽略大小写的前缀过滤, 语义 = vanilla `CommandBase#doesStringStartWith` / `getListOfStringsMatchingLastWord`; **返回新列表**, 不就地修改入参 |
| `CommandEX#getTabList` | 末尾统一 `return Function.filterStartsWith(arguments, arg[arg.length - 1])` (最后一个参数 = 光标所在词); 子指令 tab() 的结果也被同一层过滤, 各 `Command*#tab` 无需自行实现前缀匹配 |
| `CommandEX#getTabList` | `return search;` 改为拷回 `arguments`, 不再把静态列表交给调用方 (`ClientCommandHandler#autoComplete` 会就地 `commands.set(i, GRAY + name + RESET)`) |

修复后行为与其它 MC 指令一致: 前缀唯一或可延长 → 直接补全
(`/music se` → `search`, `/music sel` → `select`, `/music searchapi q` → `qqmusic`, `/music ban St` → `Steve`);
只有确实存在多个候选时才在**候选内部**轮换 (`/music se` 第二次 Tab → `searchapi`)。

### 验证记录

- `gradlew --offline build` (含 spotlessCheck) 通过
- `tmp/tabverify/` (保留, 可重跑):
  - `FunctionFilterTest`: 用真实 `Function.java` 与 vanilla 语义 oracle 逐项对照 (15 个前缀 + null/空表/大小写/
    返回列表独立性) 全绿
  - `TabCompleteSim`: 按 `GuiChat#func_146404_p_ / func_146406_a` 原样建模, 修复前后对拍 ——
    修复前 `/music se` → TAB#1 `stop`, TAB#2 `help`…; 修复后 `/music se` → `search` → `searchapi` → `select`
  - 编译运行: `javac -encoding UTF-8 -d tmp/tabverify/out src/main/java/com/Lilith/FMusic/server/core/utils/Function.java tmp/tabverify/*.java`
    → `java -cp tmp/tabverify/out FunctionFilterTest` / `TabCompleteSim`
- `/fmusic` (客户端指令, `ClientProxy` 注册到 `ClientCommandHandler`) 不受影响: 服务端没有该指令 →
  回包为空 → 公共前缀恒为空 (仍是轮换式), 但 `CommandFMusic#addTabCompletionOptions` 自己按前缀过滤,
  所以 `/fmusic p` → `pause_at_freeze`、`/fmusic h` → `hudconfig` 正常

### 教训

服务端 `addTabCompletionOptions` 返回的不是"候选项集合", 而是**客户端据以计算公共前缀的字符串表**:
必须先在服务端按当前输入词过滤, 否则 MC 会退化成"从列表首项开始的轮换菜单"。
新增带 Tab 补全的指令时, 只要复用 `CommandEX#getTabList` (或 `Function#filterStartsWith`) 即可。




## 31. 指令体验改造: 输入即提示 / 多级帮助 / 消息 i18n / 点击填充 (2026-10)

### 背景

原 `/music help` 是一次性打印 47 行固定文本 (message.json 的 `help.normal.*` / `help.admin.*`),
没有二级帮助; 文本全部硬编码中文 (英文客户端也是中文); "点我选择"按钮因为把 suggest_command
误转成 run_command 而变成直接执行; 玩家打字时没有任何用法提示。

### 改动一览

| 位置 | 内容 |
|---|---|
| `Msg` / `MsgColor` (新增) | 消息 = i18n key + 样式 + 有序参数槽; `replace(ARG.x, value)` 绑定值 (不可变), `component()` 出 translate 组件, `resolve()` 出服务端纯文本 |
| `ChatComponentSerializer` | 支持 `TranslatableComponent` -> `{"translate":key,"with":[args]}` (1.7.10 原生支持, 客户端各自翻译); `SUGGEST_COMMAND` 恢复为 `suggest_command` |
| `MessageObj` + 20 个 `*Obj` | 全部字段由 `String`(文案) 改为 `Msg`(key+参数); 删除 `message.json` 的生成/加载/校验 (`FMusic.messageFile/messageCheck/saveMessage/messageVersion`) 与 `HelpObj/HelpNormalObj/HelpAdminObj` |
| `lang/zh_CN.lang` + `en_US.lang` | 新增 `fmusic.message.*` (129 条)、`fmusic.usage.*` / `fmusic.desc.*` (每指令节点 2 条)、`fmusic.help.*`、`fmusic.hint.*`; 语言文件里**不得**出现 MiniMessage 标签 (客户端只会原样显示) |
| `CommandRegistry` (新增) | 指令树只读视图 (roots/children/find/fullPath) + 由路径推导 `fmusic.usage.<path>` / `fmusic.desc.<path>`; 各指令只需按需实现 `subs()` (hud 两级) |
| `CommandHelp` (重写) | `/music help [子指令...]` 多级帮助: 总览(普通/管理分区) + 单节点详情(用法/说明/子指令/上一级); 每行 `suggest_command` 点击填入聊天框 |
| `CommandHint` + `ClientCommandHint` (新增) | 纯逻辑提示 (不依赖 MC 类, 可独立测试) + 客户端 `StatCollector` 翻译; 随输入实时解析 token 路径, 给出候选/用法/说明 |
| `MixinGuiChat` (新增) | `@Inject(drawScreen, TAIL)` 在聊天输入框上方一行绘制提示 (半透明底 + 描边字), 随打字即时刷新; mc/width/height 来自父类 GuiScreen, 用 `(GuiScreen)(Object)this` 取, 不能 @Shadow |
| `CommandEX.getTabList` | (上一轮 §30) 按当前词过滤 + 大小写不敏感, 使 `/music HELP` + Tab 自动变成 `/music help`, 而直接执行 `/music HELP` 依旧不识别 (按歌名搜索) |

### 关键约定

- **聊天消息**: 服务端 `Msg#component()` -> translate 组件 -> 客户端渲染; 服务端不再拼文本。
- **服务端自身渲染** (HUD 数据、日志、当作普通名称用的字符串): `Msg#resolve()`, 用服务端语言 (dedicated 恒英文)。
- **样式**: 颜色/装饰放在组件上 (Msg 的 bodyColor/argColor), **不能**写进 lang (否则客户端显示 `<gold>` 原文)。
- 新增指令时: 在 `CommandEX` 注册 + (可选) 实现 `subs()`; 用法/说明只要在 lang 里加
  `fmusic.usage.<路径>` / `fmusic.desc.<路径>` 即可, 帮助与提示自动生效。

### 验证记录 (`tmp/i18n/verify/VerifyI18n.java`, 跑真实编译产物)

- `gradlew --offline build` 通过 (含 spotlessCheck/mixin AP/refmap)
- lang 完整性: 130 条 Msg 的 key 在 zh/en 均存在, `%s` 个数与声明参数一一对应, 无标签残留;
  69 个指令节点的 usage/desc key 齐备
- `Msg` -> JSON: `{"color":"gold","text":"[FMusic]","extra":[{"color":"yellow","translate":...}]}`,
  嵌套 HUD 名参数也是 translate 组件
- 点击填充: `{"action":"suggest_command","value":"/music hud "}`
- 提示: `/music` `/music ` `/music se` `/music HELP` `/music hud ` `/music hud info`
  `/music hud info color ` `/music hud info color #FF0000` `/music 周杰伦` `/hello` 行为符合预期
- Tab 容错: 服务端 `filterStartsWith` + GuiChat 算法对拍 —— `HELP -> help`, `SE -> search`,
  `SEL -> select`, `HUD -> hud`, `zzz -> 无候选`

### 教训

- 1.7.10 的 `ClickEvent.Action.SUGGEST_COMMAND` 是存在的 (GuiChat 会填输入框), 不要凭印象降级成 run_command。
- lang 文案由**客户端**渲染, 任何 MiniMessage/`§` 标记都会原样显示: 样式必须挂在组件上。
- 帮助/提示这类要在客户端遍历的结构, 不能依赖配置或玩家状态 (客户端没有服务端上下文)。

## 32. 空参数/纯样式组件序列化成 {"color":"..."} 导致聊天解析失败 (2026-10)

### 现象

`/music search` 出结果时服务端刷警告并回退纯文本 (客户端看到 adventure 的 toString 调试串),
且只有"专辑名为空"的那一行炸, 其余行正常:

```
[FMusic] 聊天JSON解析失败, 回退纯文本: {"color":"yellow","translate":"fmusic.message.page.choice","with":[...,{"color":"yellow"}],...}
com.google.gson.JsonParseException: Don't know how to turn {"color":"yellow"} into a Component
```

### 根因

i18n 改造后消息参数是组件: 歌曲专辑名/别名可能为空串 -> `Msg` 的参数槽生成
`Component.text("").color(YELLOW)`; ChatComponentSerializer 原先只在 text 非空时写 `"text"`,
于是该节点序列化成只有颜色的 `{"color":"yellow"}` —— 1.7.10 的
`IChatComponent$Serializer.deserialize` 要求节点必须有 `text` 或 `translate`, 否则抛异常
(与 §17 的 `{}` 是同一类问题; 服务端 tick 路径抛异常会崩服, 这里被 parse 兜底救回, 但玩家看到调试串)。

### 修复

| 位置 | 改动 |
|---|---|
| `ChatComponentSerializer` | 非 translate 组件**总是**输出 `"text"` (空串也写), 保证每个节点都有 text/translate |
| `Msg.Slot#asComponent` | 空字符串参数直接返回 `Component.empty()` (不再挂颜色) |

### 验证

- `tmp/i18n/verify/VerifyI18n#checkRoundTrip`: 把序列化结果交给**真实 1.7.10 解析器**
  `IChatComponent.Serializer.func_150699_a(json)` 回环解析, 覆盖 空参数搜索行+按钮 / 嵌套 translate /
  空组件 / 纯样式组件 / 无前缀消息, 7 条全通过
- 修复后的搜索行 JSON (空专辑名): `...,{"color":"yellow","text":"辰星、"},{"text":""}],"extra":[...]}`

### 教训

"组件 = 内容(text/translate) + 样式" 的序列化必须保证每个节点都有内容字段: 只带样式没有内容的节点
在 1.7.10 是非法的。给消息加参数后, 空值路径也要过一遍"真解析器回环"测试。

## 33. 迁移遗漏: HUD/歌词模板被写成 = null (HudUtils NPE) (2026-10)

### 现象

播放音乐 / HUD 刷新时线程抛 NPE (聊天消息正常, 只有 HUD 链路炸):

```
java.lang.NullPointerException: Cannot invoke "String.replace(...)"
  because "com.Lilith.FMusic.server.core.FMusic.getMessage().hud.music" is null
	at HudUtils.sendHudNowData(HudUtils.java:143)
	at PlayRuntime.musicPlayTask(PlayRuntime.java:318)
```

歌词刷新同理, 只是字段换成 `hud.klyric` (HudUtils.java:175)。

### 根因

迁移脚本把"参数拼装模板"误判成可翻译消息, 这 4 个字段在生成的 Java 里落成了 `= null`:

| 字段 | 用途 |
|---|---|
| `HudObj.music` | HUD 歌曲信息行 (`%name% %music_author%\n...by: %player%`) |
| `HudObj.klyric` | KTV 歌词 (`§b` + 歌词) |
| `LyricObj.tdata` | 翻译歌词 (`%lyric%(%lyric%)`) |
| `MusicPlayObj.musicInfo` | 歌单信息 (`SongInfoObj#getInfo`) |

(`HudObj.lyric` / `tlyric` / `LyricObj.data` 因为原表达式恰好是纯 `ARG.lyric`, 生成出的 Java 仍可编译才侥幸正常。)
message.json 时代这些字段由 JSON 反序列化填充, 改成 Java 初始化后没人赋值 → null。

### 修复

按 `git show HEAD` 的原文恢复 4 个模板表达式 (纯结构拼接, 不做 i18n), 并加注释说明"这是模板不是消息"。

### 验证 (新增两道防线)

- `VerifyI18n#checkNoNullFields`: 递归检查 `MessageObj` 对象树所有字段非 null, 并断言模板里
  `ARG.name` / `ARG.player` / `ARG.musicName` / `ARG.lyric` 占位符仍然存在
- `tmp/i18n/audit_args.py`: 静态审计 37 条带参消息 / 45 个调用点, 比对"声明参数槽 vs 调用点 replace 绑定"
  (剩余 3 处命中 `CommandEX.cost()` 内部绑定, 已确认误报)

### 教训

"默认值原本靠配置反序列化填充"的字段, 改成代码初始化时必须逐个确认; 迁移脚本产出的 `= null` 一律当红旗排查。
对象树非空检查 + 调用点参数绑定审计, 一起兜住这一类遗漏。

## 34. 手改 config.json 被重置回默认 (issues/2) (2026-10)

### 现象

手动修改 `fmusic_server/config.json` (`mutePlayMessage` / `muteAddMessage` / `adminList`) 后启动游戏,
修改不生效且文件被覆盖回默认值; 开局域网作弊后 `/music reload` 同样被重置。稳定复现。

### 根因 (两条叠加)

1. **整体重置**: `FMusic.configCheck()` 原来只要 `ConfigObj.check()` 返回 true (= 配置缺任何一个段:
   `adminList` / `economy` / `funConfig` / `limit` / `cost` / `vote` / `lyricReplace` 任一为 null),
   就 `config = ConfigObj.make()` + `saveConfig()` —— 用**全默认**覆盖用户文件。
   而 `ConfigObj.check()` 本身是修补式的 (原地补齐缺失段), 修补结果被外层直接丢弃。
   旧版本 mod 生成的配置缺新版本新增的段 -> 每次启动都触发 -> 用户手改每次都被抹掉。
   这也是 `/music reload` 的原因: `CommandReload` -> `BaseSide.reload()` -> `FMusic.init()` 走同一条 loadConfig 路。
2. **解析失败静默用默认**: `loadConfig()` 的 catch 吞掉 Gson 异常后 `config` 保持 null,
   后续 `getConfig()` 静默返回**内存**默认值 (不落盘) -> 表现就是"改了不生效"。
   常见触发: 手改时多了/少了逗号引号; 或 Windows 记事本把文件存成 **UTF-8 with BOM**
   (Gson 遇到 \uFEFF 直接 `JsonSyntaxException`, 而文件在磁盘上看起来完全正常)。

### 修复

| 位置 | 改动 |
|---|---|
| `FMusic.configCheck()` | 缺段时**保留** `check()` 修补后的对象 (用户其余设置不变), 只补 `version` 并落盘; 仅文件为空/不存在 (首次启动) 才生成完整默认配置 |
| `FMusic.loadConfig()` | 新增 `openUtf8()`: 用 PushbackReader 剥离 BOM 后再交给 Gson (config.json + cookie.json); 解析失败时用默认配置继续运行但**不写盘**, 保留用户文件 (修好 JSON 后 `/music reload` 即可生效) |
| `ConfigObj.check()` | `cost` 缺失分支不再顺带重置 `vote` (原来的语义错误) |

### 验证 (`tmp/i18n/verify/VerifyConfig.java`, 直接跑真实 `FMusic.init()` / `loadConfig()`)

- 老逻辑对照: 缺 `funConfig` 段的配置 -> `check()=true` -> 结果 `mutePlayMessage=false, adminList=[color_yr]` (复现 bug)
- 修复后: 内存与落盘都保留 `mutePlayMessage=true / muteAddMessage=true / adminList=[WanQueen]`, 且 `funConfig` 自动补齐
- UTF-8 with BOM 的 config.json 可正常读取 (旧逻辑解析失败)
- 坏 JSON: 用默认值继续运行, 用户文件**原样保留** (未被覆盖)
- 首次启动 (空文件): 仍生成完整默认配置
- 回归: i18n 验证套件 27/27, `gradlew build` 通过

### 教训

- "校验失败"不等于"必须整体重置": 能修补就修补, 只有文件不可用 (空/不存在) 时才重建。
- 读用户可手改的 JSON 必须容忍 BOM (Windows 编辑器常见)。
- 解析失败时宁可"内存用默认值 + 文件不动", 也不要覆盖用户手写的文件。

## 35. 播放器 nowTask 跨线程竞态 NPE (fml-client 日志) (2026-10)

### 现象

客户端日志 (STDERR/FMusic, fmusic_run 线程) 偶发:

```
java.lang.NullPointerException: Cannot read field "time" because "this.nowTask" is null
    at FMusicPlayer.run(FMusicPlayer.java:283)
```

并且崩溃后没有清理: HTTP 连接/解码器泄漏, `isPlay` 停在 true (客户端原版音乐被持续压制),
直到下一次 PLAY 前播放线程都无法回到干净状态。

### 根因 (跨线程竞态)

- `FMusicPlayer.nowTask` 是 `fmusic_run` 线程的"当前任务", 但 `closePlayer()` 由网络包线程调用
  (FMLNetworkEvent 处理 PLAY/STOP 时, packDo → stopPlaying), 会直接把 nowTask 置 null。
- `run()` 在 `tasks.pop()` 后把任务写入 nowTask, 然后**用 nowTask 走完整个初始化流程**:
  `connect()`/`decoder.set()` 包含 HTTP 请求与解码表初始化, 网络慢时可达数秒。
  这段窗口内若服务端发来 STOP (或下一首 PLAY), 包线程把 nowTask 置 null,
  run 线程随后读取 `nowTask.time` / `nowTask.url` 就会 NPE (第 283 行 `if (nowTask.time != 0)`)。
- 典型触发: 玩家进入世界时服务端补发 PLAY, 客户端 connect 歌曲 URL 较慢;
  歌曲结束/切歌时服务端 sendStop 紧随其后 → 两个包落在同一段初始化窗口内。
- 原来的外层 catch 只 `e.printStackTrace()` 就回到 `semaphore.acquire()`, 没有 streamClose/decodeClose,
  状态也停留在初始化中途。

### 修复 (client/core/FMusicPlayer)

- 共享状态 (`nowTask`/`tasks`/`isClose`/`reload`/`pendingTime`) 统一由 `lock` 保护; 跨线程标志改 `volatile`。
- `run()` 只使用局部变量 `task`, 不再解引用 `nowTask`; 长耗时初始化之后检查 `isCancelled(task)`
  (nowTask 已不是它) → 关闭流/解码器并丢弃任务, 不再继续播旧歌或重复初始化。
- seek 区分阶段: 启动阶段 (isPlay=false) 只更新 task.time, 由 run 在解码器就绪后统一应用;
  播放阶段才 isClose+重排队重启。取消/失败路径补 streamClose/decodeClose/finishTask,
  外层异常兜底 cleanupAfterFailure 释放资源。
- 异步 OGG 解码线程在流关闭后 read 时抛 IOException (`requireContent()`), 避免二次 NPE。
- 诊断: FMusicCore 的 PLAY/STOP 分支补上 `recv_play`/`recv_stop` debug 日志 (lang key 早已存在但未使用),
  新增 `task_cancelled` 日志; 开启 FMusic.cfg 的 debug 后可直接看出"CANCEL 先于初始化完成"的时序。

### 验证

- `./gradlew spotlessCheck build` 通过 (compileJava/refmap/checkstyle/shadowJar/reobfJar)。
- 复现条件依赖网络慢 + 切歌/停止同时到达, 无单机自动化用例; 现场开启 debug 日志后
  `task_cancelled` 与 `recv_stop` 相邻出现即命中本路径 (且不再有 NPE 堆栈)。

## 36. 歌曲尾部截断: 时长被整数除法量化到 8 秒 (2026-10, netapi)

### 现象

2:03 的歌, 客户端进度条总时长只显示 2:00, 并且播到 2:00 就停 (最后约 3 秒被切掉)。
用户测试环境: `defaultApi = netapi`, 直链 `https://music.163.com/song?id=3427211241`。

### 根因 (netapi 时长估算的整数除法)

- netapi 详情接口 `/weapi/v3/song/detail` 同时返回 `dt` (毫秒总时长) 和 `l/m/h` (size+br),
  但 `InfoObj` 只映射了 `l/m/h`, 用 `size / br * 8000` 估算时长。
- `size`/`br` 都是 long, `size / br` 是**整数除法**: `size/br = 真实秒数/8`,
  取整后再 ×8000 → 时长永远向下截断到 **8 秒的整数倍**。
- 实测 (song 3427211241「唯有追赶风的方向」): `dt = 123871 ms (2:03.871)`,
  但 `1983021 / 128000 = 15` (floor) `× 8000 = 120000 ms (2:00.000)`。
  服务端 `musicLessTime` 按 2:00 到点 → `sendStop()` → 客户端 `closePlayer()` 硬切尾部。
- 批量验证 8 首网易云歌曲: **8/8** 旧公式等于 `floor(dt/8s)*8s`, 平均误差 **3888 ms** (最大 7.0 s)。

### 修复

| 位置 | 改动 |
|---|---|
| `netapi/obj/music/info/InfoObj.Songs` | 新增 `dt` 字段, `getLength()` 优先返回 `dt` (精确毫秒) |
| `netapi/obj/music/info/InfoObj.h` | 回退公式改 `(size*8000L + br/2) / br` (先乘后除+四舍五入), `size/br<=0` 返回 0 |
| `netapi/obj/program/info/PrInfoObj` | 同样处理 (`mainSong.dt` 优先, `size*8000/bitrate` 兜底) — 电台节目链路 |
| `server/music/PlayRuntime` | `musicAllTime`=真实时长 (进度条/总时长), `musicLessTime`=时长+`fixSongTime` (停止倒计时); `time1` 把 `musicNowTime` 截断到 `musicAllTime` (fixSongTime>0 时进度条不再超过 100%) |
| `client/core/FMusicPlayer` | 新增 `eofReached`/`nearEnd`: 解码已到文件尾且 AL 队列剩余 ≤200 个 buffer (`isNearEnd()`), 以及 `queueMusic()`/`discardPending()` |
| `client/core/FMusicCore` | 收到 STOP/下一个 PLAY 时若 `player.isNearEnd()`: 不硬切, 让缓冲里的尾部音频自然播完 (新歌排队等自然结束) |

说明: 客户端起播比服务端计时晚 (连接+解码初始化 ~0.2-0.5 s), 服务端按歌曲时长到点发 STOP 时,
真正的结尾往往还在客户端 AL 缓冲队列里。服务端 play 循环的 `sendDelay` 天然会晚 0~1 s 发 STOP,
但不保证每次都够; `isNearEnd` 的收尾逻辑让"尾部不截断"变成确定行为, 也不再需要靠 `fixSongTime` 猜延迟。

### 验证 (真实接口 + 实际音频)

- 复现脚本 (cookie 取自 `run/client/fmusic_server/cookie.json`, 复刻 CryptoUtil.weapiEncrypt):
  - `tmp/netapi_verify.py`: 单曲详情/播放地址/下载实际 m4a, 解析 MP4 `mvhd`/`mdhd`
  - `tmp/netapi_verify_multi.py`: 搜索 8 首歌批量对比旧公式/新公式/dt
- 单曲结果: `dt=123871 ms`; 实际下载的 exhigh AAC 文件 `mvhd`/`mdhd` 均为 **123871 ms** (与 dt 一致);
  旧公式 `120000 ms`; 新公式 `123939 ms` (差 68 ms, 来自 ID3/容器标签字节, `dt` 存在时不会用到)
- 批量结果: 旧公式 8/8 命中 8 秒量化, 平均误差 3888 ms → 新公式平均误差 63 ms
- `./gradlew --offline spotlessCheck build` 通过
- 现场验证: 开启 `config/FMusic.cfg` 的 `debug=true`, 歌曲结尾应看到
  `收到 STOP 但已到文件尾, 让缓冲尾部自然播完` / `上一首已到文件尾, 新歌排队`, 且进度条总时长显示 2:03

### 备注

- QQ 音乐 (`QQSong.parseDuration`) / 酷狗 (`KugouSong.normalizeDuration`) 已做过毫秒归一化,
  不使用 size/br 估算, 无此 8 秒量化问题; 本次只影响 netapi (网易云)。
- `fixSongTime` 语义不变: 正值=多给尾部留时间, 负值=提前切歌; 现在它只影响停止时机, 不再污染 HUD 总时长。

## 37. AAC PNS 伪随机数 bug → 部分歌曲播放"断断续续/卡顿音" (2026-10)

### 现象

网易云歌曲 (`https://music.163.com/song?id=1958749017`, 96 kbps standard AAC) 播放时声音断断续续,
大量片段无声 (不是网络卡: 下载正常、解码不报错、进度条/时间正常走), 换一首高码率歌 (exhigh 256 kbps) 却正常。

### 根因 (AAC 解码器 PNS 的 LCG 写错 + NaN 传播)

`m4a/aac/syntax/ICStream.decodeSpectralData` 的 PNS (Perceptual Noise Substitution) 分支:

```java
randomState *= 1664525 + 1013904223;   // BUG: 只乘不加
```

正确 LCG 是 `randomState = randomState * 1664525 + 1013904223` (int 溢出即 mod 2^32)。
`randomState` 是 static 字段 (seed `0x1F2E3D4C`), 只乘不加会让它的 2 的幂因子每次 +2,
**约 14 个样本后 randomState 变成 0, 且永远为 0** (0 乘任何数还是 0)。之后每个 PNS 频带:

```
energy = 0 → scale = scaleFactors / sqrt(0) = ±Infinity → data *= Inf → 0*Inf = NaN
```

NaN 经 IMDCT/窗叠加 (filterbank 的 overlap 是跨帧状态) 污染后续帧 → 成片静音。
96 kbps 这类高压缩 AAC 大量使用 PNS 编码噪声频带, 所以整首歌 72.8% 的帧解出静音;
高码率 AAC (256 kbps) 几乎不用 PNS, 所以正常 → 与"只有部分歌卡顿"的现场一致。
PNS 频带原本应该解成"能量正确的噪声", 写错后变成静音, 听感就是音乐断断续续。

### 修复 (`m4a/aac/syntax/ICStream`)

- `randomState = randomState * 1664525 + 1013904223` (正确 LCG)
- energy<=0 时直接填 0 兜底, 避免 `0/0` 产生 NaN 再污染 IMDCT 跨帧状态

### 验证 (项目解码器 vs ffmpeg 参考解码, 逐帧)

- 复现脚本: `tmp/bench/DecodeToPcm.java` (项目 M4ADecoder 解码为 PCM)、`tmp/bench/DecodeBench.java` (帧耗时)、
  `tmp/netapi_pcm_compare.py` (与 ffmpeg 参考 PCM 逐帧 RMS 对比)
- 修复前 (song 1958749017): 9441 帧中 **6873 帧 (72.8%)** ffmpeg 有声、项目解码器静音
- 修复后: **2 帧** (仅在首尾/静音边界, 因为 ffmpeg 会按 edit list 裁掉 2 帧 AAC priming);
  按 2 帧对齐后逐帧 RMS 误差从 2486 降到 **34.4**
- 解码性能无回归: 147x 实时, 最慢单帧 25.8 ms (仅第 0 帧 JIT 预热), 每帧 PCM 样本数恒为 1024
- 对照歌曲 3427211241 (256 kbps, 几乎无 PNS): 修复前后都无静音帧差异
- `./gradlew --offline spotlessCheck build` 通过

### 备注

- 该 bug 是 JAAD 移植代码原样带入的 (`git log` 显示随 "Complete music func port" 一起提交),
  所有走 m4a/AAC 的歌曲都会受影响, 只是 PNS 使用比例不同; 本次仅改解码器 PNS, 不影响其他格式。
- 项目解码器不做 AAC priming (edit list) 裁剪, 相对 ffmpeg 参考有 ~2 帧 (≈46 ms) 的固定偏移, 听感无影响。

## 38. 播放音乐时整屏黑: 老 HUD 渲染线路的 GL 状态冲突 (2026-11)

### 现象

- 播放音乐时整个画面变黑 (世界、快捷栏、血量、聊天全没了), 日志里**一条报错都没有**。
- `/music hud enable false` (四个模块一起关) 恢复正常; 只关三个、留任意一个开着, 照样黑。
- 音乐停止播放 → 自动恢复。
- 关掉 HUD 就正常, 说明和 HUD 的**绘制动作**绑定, 不是数据/线程问题。

### 渲染线路 (一帧里的实际顺序)

| # | 发生什么 | 代码 |
|---|---|---|
| 1 | 画世界 | `EntityRenderer.renderWorld` |
| 2 | `renderGameOverlay` 开头: `glEnable(GL_BLEND)` + 暗角 (`func_73829_a`, **全屏 quad**, 靠混合做乘法变暗) | `GuiIngameForge:106-115` |
| 3 | `RenderGameOverlayEvent.Pre(HELMET)` → dango 的 `HudRenderEvent` (Song card / 灵动岛 / 左上角 Now playing) | `ForgeBridge.onOverlay` |
| 4 | `RenderGameOverlayEvent.Pre(PORTAL)` → **`FMusicCore.hudUpdate()` → `FMusicHud.update()`** | `FMusic.onRenderOverlay` |
| 5 | 传送门遮罩 / 准星 / Boss 血条 / 血量 / 护甲 / 饥饿 / 氧气 / 快捷栏 / 经验 / 睡眠黑屏 / 聊天 / TAB 列表 | `GuiIngameForge:124-174` |

关键点: 老 HUD **不是画在最后面的一块独立区域**, 它插在原版 overlay 的**正中间**,
第 5 步那些元素**不会重新设一遍** BLEND / SCISSOR / 当前颜色 / 纹理绑定 / 深度掩码,
大家共用同一套 GL 状态。所以第 4 步漏掉的状态不是影响 HUD 那一小块, 而是**整屏**:
第 5 步里的全屏合成 quad (传送门遮罩 / 睡眠黑屏 / 别的 mod 的暗角) 一旦吃到错的状态,
就是整屏黑 —— 而且 GL 不会报错。

### 逐节点状态审计 (修复前)

| 绘制点 | 改了哪些 GL 状态 | 有没有还原 | 后果 |
|---|---|---|---|
| `CoreRenderTarget.draw` (info / lyric) | `glPushMatrix`/`glTranslatef`/`glPopMatrix`、字体绘制留下的 `glColor` 与纹理绑定 | 矩阵成对; 颜色/纹理没还原 | 平时被原版 `PORTAL` 之后的 `glColor4f(1,1,1,1)` 兜住, 属于潜在脏状态 |
| `CoreRenderTarget` 滚动字幕 / KTV | `glEnable(GL_SCISSOR_TEST)` + `glScissor` + **`glDisable(GL_SCISSOR_TEST)`** | 关的时候是**无条件关** | 外层本来有裁剪的话被直接破坏 |
| 同上, 裁剪框坐标 | `scale = gameSettings.guiScale` | — | `guiScale=0`(自动) 时算错: 1080p 上真实是 4, 这里算出 3, 滚动歌词被切掉 1/4 |
| `TexRender.drawPic` ×3 (进度条 / bg1 / bg3) | `glDepthMask(false)` → `glDepthMask(true)`、**`glEnable(GL_BLEND)` → `glDisable(GL_BLEND)`** | 混合开关被**无条件关掉** | ★ 第 5 步的全屏合成 quad 以"不混合"出图 → 整屏被它覆盖成黑 |
| `PicRender.draw` (封面) | 同上 + `glShadeModel(GL_SMOOTH)` | 同上 | 同上 |
| `FMusicHud.update()` 尾部 `updateTexture()` | 绑纹理 (DynamicTexture 上传) | 没还原 | 轻微 |
| 整条线路 | **没有任何一层做状态快照 / 还原** | — | 任何一处漏掉都会外溢到整屏 |

### 根因

1. **分层缺失**: dango 移植过来的绘制有 `GlStateSnapshot` / `GlCaps` 护栏 (`LegacyGfx.guarded` 里
   push/restore), 而老的 Java HUD 线路 (`FMusic.onRenderOverlay` → `FMusicCore.hudUpdate` →
   `FMusicHud` → `CoreRenderTarget`/`TexRender`/`PicRender`) 是**裸调 GL**, 一处还原都没有。
2. **本 fork 相对上游 AllMusic 1.7.10 多加了 `glEnable/glDisable(GL_BLEND)`**: 上游的 `TexRender` /
   `PicRender` 只动 `glDepthMask`, 从不禁用混合 (`git diff tmp/AllMusic/client/forge_1_7_10/...`)。
   这个"顺手加上去"的禁用, 正好是"只在播放音乐 + HUD 打开时黑"的开关。
3. **Angelica (GTNH 的 1.7.10 渲染层) 放大了后果**: 它把 mod 的 `GL11` 调用重定向到自己的
   `GLStateManager`, 立即模式几何是**先攒后刷**; 中途改状态会"回溯"作用到已经排队的几何上,
   而且全程不抛异常、不打日志 —— 与"日志干净、静默失败"的现场完全吻合。
4. **为什么"任意一个模块开着都黑"**: 四个模块各自至少碰一处共享状态 ——
   `info`/`lyric` 走裁剪框 (滚动字幕 + KTV), `state`/`pic` 走混合与深度掩码;
   而 HUD 又没有任何还原兜底, 所以任取其一都能把脏状态带出 HUD 这一层。

### 修复

| 文件 | 改动 |
|---|---|
| `client/core/render/HudGlState.java` (新增) | HUD 的 GL 状态快照: 7 个开关 (BLEND/ALPHA_TEST/DEPTH_TEST/CULL/FOG/LIGHTING/SCISSOR) + 深度写掩码 + blendFunc + scissor box + 0/1 号纹理单元的开关与绑定 + 当前纹理单元 + 矩阵模式; `diff()` 用来点名"谁漏了" |
| `client/core/FMusicCore.hudUpdate()` | 整个 HUD 绘制包一层 `push() / try / finally restore()`; 漏状态时 `LOGGER.warn` 打一条 (只打一次), 不再静默 |
| `client/TexRender.drawPic` ×3、`client/PicRender.draw` | 混合开关和深度写掩码按**进来时的值**还原, 不再无条件 `glDisable(GL_BLEND)`; Tessellator 画完把当前颜色归位成白色; 去掉 `glShadeModel`(兼容 profile 专有入口, 而且 SMOOTH 本来就是默认值) |
| `client/CoreRenderTarget` | 裁剪框缩放改用 `new ScaledResolution(...).getScaleFactor()`; 关裁剪改成恢复**外层**的 scissor 状态, 不再无条件 `glDisable` |

护栏里只用 GL 1.1/1.4 core 就有的入口 (`glEnable`/`glIsEnabled`/`glGetBoolean`/`glGetInteger`/
`glDepthMask`/`glBlendFuncSeparate`/`glActiveTexture`/`glBindTexture`/`glScissor`/`glMatrixMode`/
`glColor4f`), 和 dango 侧 `GlStateSnapshot` 用的是同一批已审计过的调用, 不要往里加
`glPushAttrib`/`glShadeModel`/`glMultiTexCoord*f` 这类兼容 profile 专有函数 (见 §4.1 的 GL 调用审计)。

### 验证

- 本机 `gradlew` 跑不了 (GTNH convention 插件启动时要拉 GitHub 上的 manifest, 这个环境没外网),
  所以用 `javac` + 缓存里的依赖 jar (`log4j`/`gson`/`netty`/`httpclient5`) 对改动的 5 个文件做了
  类型检查, 全部通过。
- 进游戏要确认的点:
  1. 播放音乐 (歌词/封面/进度条都显示) 时画面正常, 不再整屏黑;
  2. 日志里**不应该**出现 `FMusic HUD leaked GL state` —— 出现就说明还有漏的状态, 那一行会点名;
  3. 退出播放、暂停 (`pause_at_freeze`)、切歌、HUD 配置界面 (`/fmusic hudconfig`) 都正常。

### 注意

- 老 HUD (服务端点歌, PORTAL 挂点) 和 dango HUD (HELMET 挂点) 是**两条独立线路**,
  dango 侧本来就有 `GlStateSnapshot` 护栏, 这次只动老 HUD。
- 以后往 HUD 里加任何绘制, 都不要再"顺手" `glDisable` 一个开关了 —— 要么在
  `HudGlState` 的快照范围内改, 要么按进入时的值还原。

## 39. 日志互坑: updateLoggers() 把 JourneyMap 的 logLevel 冲回 ALL (2026-11)

### 现象

- JourneyMap 配置 `journeymap.core.config` 里明明是 `"logLevel": "OFF"`, 但 `journeymap.log` /
  `fml-client` 日志里仍然大量 DEBUG (甚至 TRACE);
- 装了 FMusic 时特别明显: 进入游戏后 (`FMLLoadCompleteEvent` 之后) JM 的 DEBUG 又全部打开了。

### 根因 (log4j-core 2.0-beta9 的"临时覆盖"机制)

1. Forge 1.7.10 的 `log4j2.xml` (见 `build/rfg/minecraft-src/resources/log4j2.xml`) 里 `<Root level="all">`,
   且默认配置里**没有** `journeymap` / `org.apache.hc.*` 这些 LoggerConfig。
2. JM `initialize` (FML init 阶段): `JMLogger.init()` 把文件 appender 挂到 logger 上
   (`Journeymap-legacy/src/main/java/journeymap/client/log/JMLogger.java:97`)。
   log4j 的 `BaseConfiguration.addLoggerAppender` 发现配置树里没有 `journeymap` 的 `LoggerConfig`,
   就新建一个 (level 从 Root 复制 = ALL) 放进配置树, 并顺手调用一次 `LoggerContext.updateLoggers()`。
3. JM `postInitialize`: `JMLogger.setLevelFromProperties()` (`JMLogger.java:118-124`) 用
   `((org.apache.logging.log4j.core.Logger) logger).setLevel(Level.toLevel(logLevel, INFO))` ——
   这只改了 Logger **实例**的 `PrivateConfig` (临时覆盖), 配置树里的 `journeymap` LoggerConfig 仍是 ALL。
4. 旧 `FMusicCore.init()` 在 `FMLLoadCompleteEvent` 里调用 `ctx.updateLoggers(config)`:
   log4j 用配置树重新构建所有 Logger 的 PrivateConfig → JM 的临时 OFF 被冲掉, 回落到自己
   LoggerConfig 的 ALL (DEBUG/TRACE 全开); 其它 mod 的临时级别同样会被冲掉。
   这段代码本意是压 httpclient5 的日志, 但 `config.getLoggerConfig("org.apache.hc.client5")`
   在 Forge 默认配置里找不到, 会回退返回 **Root LoggerConfig**, 实际改的是全局 Root 级别 (ALL→INFO),
   顺带把所有 mod (含本 mod 的 `FMusicLog` debug 开关) 的 debug 输出一起关掉;
   而 shadow 进来的 httpclient5 用的是 relocate 过、没有 binding 的 slf4j-api, 本来就不写 log4j2, 无需压制。
5. JM 只在 `postInitialize` 和 Advanced 页选项改动后排队执行的 `SoftResetTask`
   (`OptionsManager.java:709` → `SoftResetTask.java:43`) 里重新 setLevel; 被冲掉后整局都不会恢复 ——
   这就是"配置里 OFF、实际一直 DEBUG"的完整链路。

### 修复 (FMusic 侧)

- 删除 `FMusicCore.init()` 里的整段 log4j 操作 (`getLoggerConfig` / `LoggerConfig.setLevel` /
  `LoggerContext.updateLoggers`), 换成一段注释说明为什么不能这么做, 防止以后又被加回来。
- 不再压制 httpclient5: 见上, 它根本不走 log4j2。

### 验证

- `tmp/log4jtest/T3.java`: 用缓存里的 `log4j-core-2.0-beta9-fixed` + 复刻 Forge 的 log4j2.xml
  跑通完整链路: JM postInit `setLevel(OFF)` → 任意 `updateLoggers()` → `journeymap level=ALL, debug=true`,
  同时其它 logger 落到 Root INFO;
- `tmp/log4jtest/T4.java`: 验证 JM 侧修复写法 (写配置树 `LoggerConfig` + `logger.setLevel` 立即生效),
  之后任何 `updateLoggers()` 都不会再把级别冲掉;
- 编译: `./gradlew compileJava` **BUILD SUCCESSFUL** (2m36s); `./gradlew spotlessCheck`
  **BUILD SUCCESSFUL** (16s)。

### 教训

- `Logger.setLevel(...)` 永远是**临时**的; 要持久必须改配置树里的 `LoggerConfig`。
- `LoggerContext.updateLoggers()/reconfigure()` 是**全局**操作, 会冲掉所有 mod 的临时级别;
  mod 里不要用它改全局日志级别。降噪要么只碰自己的 logger 实例, 要么交给整合包的 `log4j2.xml`。
- JourneyMap 侧根治: `JMLogger.setLevelFromProperties()` 应先把级别写进配置树
  (没有精确 LoggerConfig 时用 `BaseConfiguration.addLogger` 建一个), 再对 logger 实例 `setLevel`
  让当前实例立即生效; 不要调全局 `updateLoggers()`。

## 40. 输入法 (IME) 在 DangoMusic 输入框里打不了中文 (2026-11)

### 现象

- 打开内置播放器 (`M`) 后, 左栏搜索框 / 歌单筛选框 / 设置里的音频缓存路径框用中文输入法打字时
  **汉字进不来**: 好一点的情况是拼音字母留在框里、选完字提交的汉字没了 (更差的情况是整串都不进来);
  英文键盘打字一切正常。
- 原版聊天框 (原版 `GuiTextField`) 反而能打中文 —— 说明问题只在**自绘**输入框上。

### 根因 (两条输入路径, 各自丢一次)

1. **lwjgl3ify (GTNH 运行时的输入层: LWJGL2 的 API + SDL3 后端)**
   - SDL 只在 `SDL_StartTextInput` 打开时才会派发 `SDL_EVENT_TEXT_INPUT` (输入法提交的文本);
     lwjgl3ify 的 `TextFieldHandler.beginTextInput()` 只在**原版 `GuiTextField` 获得焦点**时
     (`me.eigenraven.lwjgl3ify.mixins.early.game.MixinGuiTextField#setFocused`) 被调用。
     DangoMusic 的输入框是自绘的、不是 `GuiTextField`, 所以 SDL 文本输入从来没被打开过;
   - 字母键仍会以 `SDL_EVENT_KEY_DOWN` 走进来 (lwjgl3ify 的 `handleKeyEvent` 会把
     `SDL_GetKeyFromScancode` 的字符塞进 key event), 于是"拼音字母进得来、提交的汉字进不来";
   - lwjgl3ify 为这种情况留了公开 API `me.eigenraven.lwjgl3ify.api.InputEvents`
     (`beginTextInput` / `endTextInput` / `KeyboardListener#onTextEvent`), 但没人替我们调 ——
     原版 `GuiTextField` 走的是 mixin, 我们自绘的框不在那条路上。
2. **纯 LWJGL 2 (没装 lwjgl3ify)**
   - LWJGL 2 的 `WindowsKeyboard#handleChar`: 有配对的按键事件就把字符挂到它身上 (普通打字),
     没有就 `putEvent(keyCode = 0, state = 0, ch)` 造一条**纯字符事件** (输入法提交就是这种);
   - 1.7.10 的 `GuiScreen#handleKeyboardInput` 只在 `Keyboard.getEventKeyState()` 为真时才调 `keyTyped`,
     于是这类事件被整条丢掉 —— 这正是 InputFix 修的根因。

### 修复

- 新增 `dango/mc1710/LegacyTextInput.kt` (平台层), 两条路都覆盖:
  - **lwjgl3ify 在场**: 反射调 `InputEvents.beginTextInput()/endTextInput()` 开关 SDL 文本输入,
    并用 `java.lang.reflect.Proxy` 注册一个 `KeyboardListener` 收 `onTextEvent` (一次提交的多个汉字
    作为一整段文本送进来);
  - 严格绑定: `textEventsActive` 只有 `begin()` 成功**且**订阅成功才为真 —— 半套生效 (开了 SDL
    文本输入却收不到文本事件) 会让每个字符都丢掉, 比不修更糟;
  - **lwjgl3ify 不在**: `imeCharOrNul()` 用 InputFix 的判据 (`keyState = false` + `keyCode = 0` +
    真字符) 把组字结果取出来; 装了 `InputFix` (`Loader.isModLoaded("InputFix")` 或类在场) 时让位,
    免得同一个字进两遍;
  - lwjgl3ify 的 API 全部反射访问 (它不是本模组的编译期依赖, 同一份 jar 也要能跑在纯 LWJGL 2 上),
    拿不到就只退化到"纯 LWJGL 2 那套", 不会因为缺类崩。
- 平台层 `LegacyMusicScreen` 接线:
  - `initGui` 订阅 + `reset()`, `onGuiClosed` 退订 + `reset()` —— SDL 文本输入是**窗口级**的,
    界面关掉还留着会让原版聊天和其它 mod 的输入框输入重复;
  - `drawScreen` 每帧 `LegacyTextInput.setFocused(screen.textInputActive)` —— 这次把上游预留、
    移植时只剩声明的 `MusicScreen.textInputActive` (搜索 / 筛选 / 设置编辑) 真正接上了;
  - `keyTyped` 在 `textEventsActive` 时**丢掉按键事件里的可打印字符**: SDL 对每个可打印键既发
    key event 又发 text event, 只认 TextEvent 才不会输两遍 (ModularUI2 的输入框也是这么做的);
    回车 / Esc / 退格 / Ctrl 组合这些控制键不受影响, 照旧按 keyCode 走;
  - `handleKeyboardInput` 补发纯 LWJGL 2 的组字字符, 只送进文本框, 不触发快捷键。
- 提交的文本按字符逐个走 `MusicScreen.keyTyped(c, Keys.NONE)`, 和本地按键同一个入口,
  所以焦点 / 光标 / 退格 / `Tab` 这些逻辑不用维护两套。

### 验证

- `./gradlew compileKotlin` / `compileJava` / `spotlessCheck` / `build` 全部 **BUILD SUCCESSFUL**。
- 反射用到的 API 面逐个核对过**运行时版本** `lwjgl3ify-3.0.33-dev.jar` 的 class 常量池:
  `InputEvents.beginTextInput / endTextInput / addKeyboardListener / removeKeyboardListener`、
  `InputEvents$KeyboardListener.onTextEvent`、`InputEvents$TextEvent.text` 全部存在 (3.0.34 源码也逐行读过)。
- `tmp/imetest/ImeProbe.java`: 拿真实 jar 跑了一遍 `LegacyTextInput` 里那套反射 —— 句柄全部解析成功,
  `Proxy` 真的收到了 `onTextEvent` 并从 `TextEvent.text` 读出了 `"中国abc"`;
  没有 MC 时 `beginTextInput` 按预期链接失败 (正好验证我们那条 catch: 绝不"半开")。
- 实机 (进游戏点搜索框用输入法打中文 / 再切英文确认不重复) 仍待验证。

### 教训

- 1.7.10 的 `GuiScreen#handleKeyboardInput` **只处理 `keyState = true` 的事件**: 任何"输入法 / Alt 码"
  这类纯字符事件都会被丢掉, 自绘输入框必须自己补; 这也是为什么 `InputFix` 要整段替换这个方法。
- SDL (lwjgl3ify) 下 "key event 里带的字符" 与 "text event" 是两份, 只用其中一份, 否则重复输入。
- 窗口级的输入开关 (SDL 文本输入) 必须跟着界面生命周期严格复位, 否则会波及原版聊天和其它 mod。

## 41. 输入框打字重复: 动态代理的 InvocationHandler 把 equals/hashCode 返回值丢了 (2026-11-30)

### 现象

- 打开内置播放器 (`M`) 后在搜索框 / 歌单筛选框 / 设置路径框打字: 按一次键或输入一个汉字,
  框里出现 **多个重复字符**; **界面重开的次数越多, 重复的字符越多** (每重开一次 +1 份)。
- 英文和输入法提交的中文都一样重复; 从 lwjgl3ify 侧看, `InputEvents.keyboardListeners` 只增不减。

### 根因

`LegacyTextInput.subscribe()` 用 `Proxy.newProxyInstance` + `InvocationHandler` 注册
`InputEvents.KeyboardListener`。handler 里 `when (m.name)` 只当**语句**用, 之后无条件 `return null`,
于是三个 Object 方法分支算出的结果全被丢弃:

- `equals` 返回 null → `InputEvents.removeKeyboardListener` 是 `ArrayList.remove(listener)`,
  内部 `o.equals(element)` 拆箱 Boolean 时 NPE, 被 `unsubscribe()` 的
  `catch (t: Throwable)` 吞掉 → **监听器从来没有被真正移除**;
- 每次重开界面 `initGui()` 又 `subscribe()` 一个新代理, 旧的都留在列表里;
  打字时 `injectTextEvent` 遍历列表, 每个残留代理都把同一段文本派给**当前**回调 → 重复 n 份;
- `hashCode` / `toString` 返回 null 同样会污染任何用哈希容器或字符串拼接的调用方。

### 修复

- `LegacyTextInput.kt`: 把 `when` 改成**表达式**直接作为 handler 的返回值 —
  `onTextEvent` 分支显式返回 `Unit` (void 方法, Proxy 忽略返回值), 其它方法 `else -> null`;
- 顺带加一道守卫: `onTextEvent` 只在 `self === listener` (当前注册的代理) 时派发,
  以后即使再出现"移除失败"的回归, 残留代理也不会重复输入。

### 验证

- `./gradlew compileKotlin` / `./gradlew build` **BUILD SUCCESSFUL**。
- `javap -p -c` 检查编译产物 `subscribe$lambda$0`: `hashCode` 分支 `Integer.valueOf`、
  `equals` 分支 `Boolean.valueOf`、`toString` 分支返回 `"FMusicTextInput"`, 最后统一 `areturn`,
  不再是无条件 null。
- `tmp/imetest/ProxyFixProbe.java` (真实 `lwjgl3ify-3.0.33-dev.jar` + 反射读 `keyboardListeners`):
  - 旧 handler 复现: remove 时 NPE、监听器残留、重开一次变 2 个、一次输入派发 2 次;
  - 修复后: equals/hashCode/toString 返回值正确、remove 后列表为空、
    200 轮 add/remove 不残留、残留代理不派发、TextEvent 文本正常送达。
- `tmp/imetest/KotlinRealProbe.java`: 直接执行**编译产物里的真实 `LegacyTextInput`**
  (最小桩覆盖它只引用不执行到的 `Loader` / `Keyboard` / `DangoLogger`) + 真实 lwjgl3ify jar:
  - `subscribe()` 出来的代理 `equals(self)=true`、`equals(other)=false`、
    `hashCode()==identityHashCode`、`toString()=="FMusicTextInput"`、TextEvent 文本送达;
  - `unsubscribe()` 后 `keyboardListeners` 为空; 100 轮 subscribe/unsubscribe 数量始终 1 → 0;
  - 残留旧代理被 `self === listener` 挡住不派发; resize 重复 `subscribe` 不重复注册。
- 实机 (进游戏反复开关界面打字确认不重复) 仍待验证。

### 教训

- Kotlin 的 `when` 当语句用不会报错; 而 `Proxy` 的 Object 方法 (equals/hashCode/toString)
  必须由 handler **返回**结果。漏 return 的症状出现在容器代码里 (NPE 被上层 catch 吞掉),
  从注册点完全看不出来。
- 成对的全局 add/remove 监听器, 真机验证要包含"重开 N 次后监听器数量不增长"这一项。


