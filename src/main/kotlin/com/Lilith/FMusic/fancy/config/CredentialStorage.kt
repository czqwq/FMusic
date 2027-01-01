package com.Lilith.FMusic.fancy.config

import com.Lilith.FMusic.fancy.FancyLogger
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Locale

/** Credential storage is chosen once at startup, before any provider opens its session. */
internal class CredentialStorage(private val legacy: Path, private val privateRoot: Path, val inConfig: Boolean) {
    val directory: Path = if (inConfig) legacy else privateRoot
    var migrationFailed = false
        private set
    private var available = false

    fun prepare() {
        try {
            createParents(directory, directory)
            available = true
        } catch (e: IOException) {
            failed(e)
            return
        }
        val source = if (inConfig) privateRoot else legacy
        for (name in files) {
            val old = source.resolve(name)
            val target = directory.resolve(name)
            try {
                if (!Files.exists(old, NOFOLLOW_LINKS)) continue
                checkTree(source, old.parent)
                if (!inConfig && name in emptyTemplates && placeholder(name, target)) Files.delete(target)
                if (Files.exists(target, NOFOLLOW_LINKS)) {
                    // Keep another instance's or a more recent login file. Retire the old copy
                    // from the shareable directory while retaining it in the private directory.
                    if (inConfig) continue
                    val archive = Files.createTempDirectory(directory, "migrated-")
                    move(old, archive.resolve(name), archive)
                } else {
                    move(old, target, directory)
                }
            } catch (e: IOException) {
                failed(e)
            }
        }
    }

    fun path(name: String): Path {
        if (!available) throw IOException("Credential storage is unavailable")
        val target = directory.resolve(name)
        check(target.normalize().startsWith(directory))
        checkTree(directory, target)
        return target
    }

    private fun failed(error: IOException) {
        migrationFailed = true
        FancyLogger.warn("Fancy Music credential storage migration failed ({})", error.javaClass.simpleName)
    }

    private fun move(source: Path, target: Path, root: Path) {
        createParents(root, target.parent)
        if (Files.isSymbolicLink(source) || !Files.isDirectory(source, NOFOLLOW_LINKS) &&
            !Files.isRegularFile(source, NOFOLLOW_LINKS)) throw IOException("Unsupported credential file type")
        if (Files.exists(target, NOFOLLOW_LINKS)) throw FileAlreadyExistsException(target.toString())
        if (Files.getFileStore(source) == Files.getFileStore(target.parent)) {
            Files.move(source, target)
            return
        }
        val stage = Files.createTempDirectory(target.parent, ".dango-move-")
        try {
            val staged = stage.resolve("data")
            if (Files.isRegularFile(source, NOFOLLOW_LINKS)) {
                Files.copy(source, staged, NOFOLLOW_LINKS)
            } else {
                Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.createDirectory(staged.resolve(source.relativize(dir)))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (!attrs.isRegularFile) throw IOException("Unsupported file inside credential profile")
                        Files.copy(file, staged.resolve(source.relativize(file)), NOFOLLOW_LINKS)
                        return FileVisitResult.CONTINUE
                    }
                })
            }
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE)
            removeTree(source)
        } finally {
            removeTree(stage)
        }
    }

    private fun createParents(root: Path, path: Path) {
        checkTree(root, path)
        Files.createDirectories(path)
        if (root.startsWith(privateRoot)) {
            secure(privateRoot.parent)
            secure(privateRoot)
            if (path != privateRoot) secure(path)
        }
    }

    private fun secure(path: Path) {
        if (Files.isSymbolicLink(path)) throw IOException("Credential directory is a symbolic link")
        if (Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS) != null) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
        }
    }

    private fun checkTree(root: Path, target: Path) {
        for (part in generateSequence(target) { it.parent }.takeWhile { it.startsWith(root.parent) }) {
            if (Files.isSymbolicLink(part)) throw IOException("Credential path is a symbolic link")
        }
    }

    private fun placeholder(name: String, target: Path): Boolean =
        Files.isRegularFile(target, NOFOLLOW_LINKS) && Files.size(target) <= 8 &&
            String(Files.readAllBytes(target), Charsets.UTF_8).trim() in emptyTemplates.getValue(name)

    private fun removeTree(root: Path) {
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        private val files = listOf("netease_cookie.txt", "qq_session.json", "kugou_session.json", "kugou_device.json",
            "bilibili/cookie.json", "bilibili/qr.json", "bilibili/device.properties", "apple-account",
            "qq_session.json.tmp", "kugou_session.json.tmp", "kugou_device.json.tmp")
        private val emptyTemplates = mapOf("netease_cookie.txt" to setOf(""), "bilibili/cookie.json" to setOf("", "[]"))

        fun forInstance(config: Path, inConfig: Boolean): CredentialStorage {
            val windows = System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)
            val home = System.getenv(if (windows) "USERPROFILE" else "HOME").orEmpty()
                .takeIf { it.isNotBlank() } ?: System.getProperty("user.home")
            val legacy = config.toAbsolutePath().normalize()
            val instance = legacy.toString().let { if (windows) it.lowercase(Locale.ROOT) else it }
            val key = MessageDigest.getInstance("SHA-256").digest(instance.toByteArray(Charsets.UTF_8))
                .take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
            return CredentialStorage(legacy, Paths.get(home).resolve(".dango").resolve(key).toAbsolutePath().normalize(), inConfig)
        }
    }
}
