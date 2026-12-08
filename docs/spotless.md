# Spotless 格式化与检查

## 适用症状

GTNHGradle 2.0.34 需要 Java 25。仓库在 `gradle/gradle-daemon-jvm.properties` 中为 Gradle 守护进程指定了 Java 25，优先于 `JAVA_HOME` 和 `org.gradle.java.home`。共享 Spotless 配置使用的 `ktfmt 0.39` 无法解析 Java 25 的版本号。

首次失败通常出现在 `:spotlessKotlin`，从堆栈里的 `JavaVersion.parse` 可以找到 `IllegalArgumentException: 25.0.4.1` 或 `25.0.1`。解析器初始化失败后，后续文件会在 `:spotlessKotlinApply` 显示 `LINE_UNDEFINED` 和 `NoClassDefFoundError: Could not initialize class com.facebook.ktfmt.format.Parser`。这些错误共用一个根因，单次运行中会列在多个 Kotlin 文件上。让整个 Gradle 运行在 JDK 21 会在加载 GTNHGradle 插件时因 JVM 版本不足而失败。

## 离线运行

在 FMusic 仓库根目录打开 PowerShell 7，按本机安装位置调整命令中的 `JAVA_HOME` 和 `formatterJava`。命令依赖本机已有的 Gradle、Spotless 和 ktfmt 缓存。

临时 Gradle 初始化脚本将 Kotlin 格式化委托给 JDK 21 子进程中的 `ktfmt 0.39`，沿用原有格式化版本、空白规则、目标文件与排除项。Gradle 继续运行在 Java 25 下。`spotlessApply` 会写入格式化结果，成功后再执行 `spotlessCheck`。

```powershell
& {
    $ErrorActionPreference = 'Stop'
    if (-not (Test-Path -LiteralPath '.\gradlew.bat' -PathType Leaf)) {
        throw '请在 FMusic 仓库根目录运行。'
    }

    $tempDir = Join-Path $PWD.Path 'tmp'
    $formatterInit = Join-Path $tempDir 'codex-spotless-jdk21.init.gradle'
    if (Test-Path -LiteralPath $formatterInit) {
        throw "临时初始化脚本已存在：$formatterInit"
    }

    $previousJavaHome = $env:JAVA_HOME
    try {
        New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
        $env:JAVA_HOME = 'D:\java25'
        Set-Content -LiteralPath $formatterInit -Encoding utf8NoBOM -Value @'
gradle.beforeProject { project ->
    project.afterEvaluate {
        def spotless = project.extensions.findByName('spotless')
        if (spotless == null) {
            return
        }
        def nativeCmd = spotless.getClass().getClassLoader().loadClass('com.diffplug.spotless.generic.NativeCmdStep')
        def formatterJava = new File('D:/jdk-21.0.4/bin/java.exe')
        spotless.kotlin { format ->
            format.clearSteps()
            format.addStep({ provisioner ->
                def formatterJars = provisioner.provisionWithTransitives(true, ['com.facebook:ktfmt:0.39'])
                def classpath = formatterJars.collect { it.absolutePath }.join(File.pathSeparator)
                nativeCmd.create('ktfmt', formatterJava, ['-Dfile.encoding=UTF-8', '-cp', classpath, 'com.facebook.ktfmt.cli.Main', '-'])
            } as java.util.function.Function)
            format.trimTrailingWhitespace()
            format.indentWithSpaces(4)
            format.endWithNewline()
        }
    }
}
'@
        $gradleFormatOptions = @('--offline', '--console=plain', '--no-configuration-cache', '--init-script', $formatterInit)
        & .\gradlew.bat @gradleFormatOptions --no-build-cache --rerun-tasks spotlessApply
        if ($LASTEXITCODE -ne 0) {
            throw "spotlessApply 失败，退出码 $LASTEXITCODE。"
        }
        & .\gradlew.bat @gradleFormatOptions spotlessCheck
        if ($LASTEXITCODE -ne 0) {
            throw "spotlessCheck 失败，退出码 $LASTEXITCODE。"
        }
    } finally {
        $env:JAVA_HOME = $previousJavaHome
        if (Test-Path -LiteralPath $formatterInit -PathType Leaf) {
            Remove-Item -LiteralPath $formatterInit
        }
    }
}
```

首次应用时，`--rerun-tasks --no-build-cache` 会重新生成 Spotless 任务输出，避免复用先前缓存的解析器报错。`--offline` 继续使用本机的依赖缓存。命令结束时会清理临时脚本，并恢复当前 PowerShell 会话的 `JAVA_HOME`。

## 已验证结果

2026-12-09 在 FMusic `2ce06b8` 上，使用本机 Gradle 9.7.1、Java 25 与 JDK 21.0.4，`spotlessApply`、`spotlessCheck` 和 `git diff --check` 均通过。本次格式化触及 [点歌模块](../src/main/kotlin/com/Lilith/FMusic/client/pointsong) 的 5 个 Kotlin 文件。仓库默认配置中的 `ktfmt 0.39` 在 Java 25 下重新执行时仍会遇到这个兼容问题。
