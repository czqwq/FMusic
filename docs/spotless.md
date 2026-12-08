# Spotless 格式化与检查

Gradle 守护进程按仓库的 `gradle/gradle-daemon-jvm.properties` 使用 Java 25。在仓库根目录运行本地 Wrapper。

```powershell
.\gradlew.bat spotlessApply
.\gradlew.bat spotlessCheck
```

`spotlessApply` 将格式化结果写回源码，`spotlessCheck` 检查格式。CI 使用相同的项目配置。首次运行需要解析 ktfmt 0.63 和相关依赖，缓存齐全后可加 `--offline`。如果本机缓存未通过 `GRADLE_USER_HOME` 指定，可用 `-g D:\gradle_cache` 选择现有缓存目录，路径按本机调整。

## Java 25 下的 Parser 初始化错误

提交 `289e9ad2` 新增的五个点歌界面 Kotlin 文件进入了 Spotless 的扫描范围。共享脚本固定的 ktfmt 0.39 使用 Kotlin 1.6.10 的解析器，首次初始化时会在 Java 25 的版本解析处抛出 `IllegalArgumentException`。同一进程随后会为其他文件报告 `LINE_UNDEFINED` 和 `NoClassDefFoundError: Could not initialize class com.facebook.ktfmt.format.Parser`。

项目在 `build.gradle.kts` 中将 Kotlin 格式化器更新为 ktfmt 0.63，使用 Kotlin 2.3.20 的解析器。Kotlin 文件目标、移植目录的排除项、`spotless:off` 与 `spotless:on` 标记和空白处理规则沿用原配置。排查缓存时可对两条命令加 `--rerun-tasks --no-build-cache`，强制重新执行。
