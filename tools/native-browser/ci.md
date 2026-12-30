# FancyBrowser 原生构建

[工作流](../../.github/workflows/browser-native-pr.yml) 在 Windows、Linux 和 macOS 的 x64、ARM64 环境分别构建。它只构建 Electron 运行包与原生桥，独立于 Gradle 和原生音频工作流。

## 触发与产物

在 Actions 中手动运行 **FancyBrowser native packages** 可重建全部六个平台。新建、重新打开或更新 PR 时，工作流检查浏览器构建脚本、Electron 应用与原生源码、共享帧定义、Java 进程接口和 Kotlin GPU 接口等输入。更新 PR 时优先检查本次推送。合入平台目录里的二进制和校验清单不会触发重复构建。

每个平台都会上传两份 Actions 产物。以 Windows x64 为例。

| 产物 | 保留时间 | 内容 |
| --- | --- | --- |
| `FancyBrowser-runtime-windows-x64` | 7 天 | 手动安装包与同名 `.sha256` |
| `FancyBrowser-native-windows-x64` | 30 天 | `frame.node`、Windows 专用的 `FancyGpu.dll`、头文件许可证和 `SHA256SUMS` |

下载运行包后先解开 Actions 外层 ZIP。核对内层归档和工作流摘要中的 SHA-256。Windows 可用 `Get-FileHash`，Linux 可用 `sha256sum -c *.sha256`，macOS 可用 `shasum -a 256 -c *.sha256`。再按[手动安装说明](README.md)展开内层 ZIP 或 `.tar.gz`。Linux 和 macOS 请保留可执行权限与符号链接。只安装来源可信的构建。

工作流也会用本次构建的原生桥、官方 ZIP 和 Java 8 兼容的安装器执行离线安装回归，检查空缓存预加载、取消、并发、已安装版本复用及损坏修复。Linux 和 macOS 还会检查执行权限修复，macOS 检查签名应用目录布局和框架链接修复。此步骤不启动 Minecraft。修改安装器或安装回归脚本也会触发六平台验证。

## 依赖更新 PR

手动构建和 fork PR 只上传产物。同仓 PR 的六个平台均验证通过后，单独的写入任务核对源 PR 状态、构建输入与各平台清单，只将原生桥、许可证和清单写入 `tools/native-browser/electron/<系统>-<架构>/`。该任务不执行下载的产物或源 PR 脚本。运行包仅保留在 Actions。

有变更时，工作流从源 PR 当前分支提交创建或更新 `codex/browser-native-pr-<编号>`，向源分支发起草稿 PR。请在仓库 Settings → Actions → General 中允许 GitHub Actions 创建 PR。构建过程中出现无关提交会保留这些提交。构建输入已变更、原 PR 已关闭或提交在发布过程中变化时跳过更新。

## 本地验证

从仓库根目录执行，使用 Python 3.12 或更新版本。验证脚本会运行归档中的 Electron，请仅验证可信的本地构建。最后一个参数指定尚不存在的原生文件输出目录。

```powershell
./tools/native-browser/electron/build.ps1 -Architecture x64 -Package
python tools/native-browser/verify-package.py windows x64 build/browser build/checked-windows-x64
```

Windows ARM64 把上述 `x64` 换为 `arm64`，并安装对应 Visual Studio C++ 工具链。Linux 与 macOS 的脚本按当前机器架构构建，下面以 Linux x64 为例。

```bash
bash tools/native-browser/electron/build.sh
python3 tools/native-browser/verify-package.py linux x64 build/browser build/checked-linux-x64
```

传入 `--installer-cache <目录>` 可额外运行安装器检查，目录内应只有一个匹配该平台架构的官方 Electron ZIP，需使用支持 `javac --release 8` 的本机 JDK。

验证脚本检查归档摘要、许可证和应用源码，启动包内 Electron 的 Node 模式，核对架构并加载 `frame.node`。随后写入一帧 2×1 的测试图像，逐字节比对共享文件中的帧头与像素。Windows 额外核对 GPU 库的 PE 架构与 JNI 符号。游戏内渲染、GPU 互操作、音频、网页播放和小窗操作仍需客户端回归。
