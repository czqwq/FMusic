package com.Lilith.FMusic.dango

import com.Lilith.FMusic.dango.config.ConfigManager
import com.Lilith.FMusic.dango.config.CredentialStorage
import com.Lilith.FMusic.dango.event.Event
import com.Lilith.FMusic.dango.event.EventManager
import com.Lilith.FMusic.dango.module.Module
import com.Lilith.FMusic.dango.module.ModuleManager
import com.Lilith.FMusic.dango.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.dango.platform.Platform

import java.nio.file.Path

/**
 * Fancy Music 的核心：事件系统 + 模块 + 设置。所有 Minecraft 版本共用这一份。
 * 和游戏打交道的地方都通过 [Platform]，由各版本的平台层在启动时传进来。
 */
class FancyMusic private constructor(val platform: Platform) {
    companion object {
        /** 保留原有模块标识，供旧按键配置等入口继续使用。 */
        const val MOD_ID = "fmusic_dango"
        const val NAME = "Fancy Music"

        lateinit var instance: FancyMusic
            private set

        @JvmStatic
        fun flagEnabled(name: String): Boolean = try {
            (System.getProperty("fancymusic.$name") ?: System.getProperty("dangomusic.$name")).toBoolean()
        } catch (_: SecurityException) {
            false
        }

        /** 平台层在 mod 初始化时调用：注册模块、读取设置 */
        @JvmStatic
        fun start(platform: Platform, modules: List<Module>) {
            instance = FancyMusic(platform)
            instance.init(modules)
        }

        @JvmStatic
        fun callEvent(event: Event) {
            if (::instance.isInitialized) instance.eventManager.callEvent(event)
        }
    }

    /** 普通设置与缓存仍按 Minecraft 实例存放。 */
    val clientDir: Path = platform.configDir
    internal lateinit var credentials: CredentialStorage
        private set

    val eventManager = EventManager()
    val moduleManager = ModuleManager(eventManager)
    val configManager = ConfigManager(moduleManager, clientDir.resolve("config.json"))

    private fun init(modules: List<Module>) {
        clientDir.toFile().mkdirs()

        modules.forEach { moduleManager.register(it) }
        moduleManager.load()

        configManager.load()
        val useConfig = modules.filterIsInstance<NeteaseMusicModule>().firstOrNull()?.credentialsInConfig?.get() == true
        credentials = CredentialStorage.forInstance(clientDir, useConfig)
        credentials.prepare()
        eventManager.addListener(configManager)
        configManager.installShutdownHook()
    }
}
