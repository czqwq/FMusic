# FMusic 仓库工作说明

## Gradle 验证

- 使用仓库自带的 Gradle Wrapper 和本机现有的 Gradle 缓存。Windows 下从仓库根目录调用 `.\gradlew.bat`。禁止擅自复制 Gradle User Home 或 Wrapper。编译验证须先取得用户或自动审核授权。
- 如果 Java 25 下的 `spotlessKotlin` 或 `spotlessKotlinApply` 报 `ktfmt 0.39` 的 `Parser` 无法初始化，按 [Spotless 格式化与检查](docs/spotless.md) 用 JDK 21 单独运行该格式化器。Gradle 和 GTNHGradle 插件继续使用 Java 25。
