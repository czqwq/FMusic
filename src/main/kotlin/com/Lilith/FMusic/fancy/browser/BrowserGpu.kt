package com.Lilith.FMusic.fancy.browser

import java.nio.file.Files
import java.nio.file.Path

/** Call init only for the verified Electron installation. No GL calls on the host launch thread. */
object BrowserGpu {
    @Volatile var loaded = false
        private set

    @JvmStatic
    @Synchronized fun init(path: Path): Boolean {
        if (loaded) return true
        return try {
            if (!Files.isRegularFile(path)) return false
            System.load(path.toAbsolutePath().toString())
            loaded = abi() == 1
            loaded
        } catch (_: LinkageError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private external fun abi(): Int
    external fun open(token: String, texture: Int): Boolean
    external fun lock(): Int
    external fun unlock(): Boolean
    external fun close()
}
