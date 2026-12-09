# FMusic 仓库工作说明

## Gradle 验证

- 使用仓库自带的 Gradle Wrapper 和本机现有的 Gradle 缓存。Windows 下从仓库根目录调用 `.\gradlew.bat`。禁止擅自复制 Gradle User Home 或 Wrapper。编译验证须先取得用户或自动审核授权。
- 默认的 `spotlessApply` 和 `spotlessCheck` 在 Java 25 上使用项目指定的 `ktfmt 0.63`。首次解析该版本和依赖后，可以用本机缓存离线运行。回归原因及复现命令见 [Spotless 格式化与检查](docs/spotless.md)。
- Modern 取色和点歌无损切档可用 `runClient25` 的 Debug Capture 回归。场景、音频样本和结果说明见 [客户端回归](docs/dango-port.md#客户端回归)。

## 原生音频

- 多平台原生库使用 `gh api` 按产物 ID 下载工作流上传的单文件，核对 SHA-256 和架构后放入资源目录，并同步更新清单。具体命令和平台路径见 [原生音频构建说明](tools/native-audio/README.md)。
