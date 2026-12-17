package com.Lilith.FMusic.dango.fanqie

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties

internal object FanqieStorage {
    val root by lazy {
        val dir =
            System.getProperty("fmusic.fanqie.dir")?.let(::File)
                ?: com.Lilith.FMusic.dango.FancyMusic.instance.clientDir
                    .resolveSibling("fanqie")
                    .toFile()
        dir.resolve("cache").mkdirs()
        dir
    }
    val cache
        get() = root.resolve("cache")

    val shelfFile
        get() = root.resolve("shelf.properties")

    fun read(file: File) =
        Properties().apply {
            if (file.isFile) file.inputStream().use { load(it) }
        }

    private val settingsFile
        get() = root.resolve("books.properties")

    val settings by lazy { read(settingsFile) }

    @Synchronized
    fun update(change: Properties.() -> Unit) {
        val copy =
            Properties().apply {
                putAll(settings)
                change()
            }
        if (copy == settings) return
        val tmp = root.resolve("books.tmp")
        tmp.outputStream().use { copy.store(it, null) }
        Files.move(tmp.toPath(), settingsFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        synchronized(settings) {
            settings.clear()
            settings.putAll(copy)
        }
    }

    fun resource(name: String) =
        javaClass.getResourceAsStream("/fanqie/$name")!!.bufferedReader().use {
            it.readText().removePrefix("\uFEFF")
        }
}
