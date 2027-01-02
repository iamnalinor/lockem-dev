package dev.nalinor.lockem.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission.GROUP_WRITE
import java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE
import java.util.zip.CRC32
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

private val queue = Mutex()

private class Operation(
    val directory: File,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Operation>
}

/** Acquire the JVM queue before opening the inode. Nested writes reuse the same descriptor. */
internal suspend fun <T> File.exclusive(
    io: CoroutineDispatcher = Dispatchers.IO,
    block: suspend () -> T,
): T {
    if (coroutineContext[Operation]?.directory == this) return block()
    return withContext(NonCancellable) {
        queue.withLock {
            withContext(io + Operation(this@exclusive)) {
                FileChannel.open(resolve("operation").toPath(), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                    channel.lock().use { block() }
                }
            }
        }
    }
}

internal class UnsafeStatePath : IOException()

internal class StateFile(
    private val dir: File,
    private val name: String,
) {
    private val current = dir.resolve(name)
    private val old = dir.resolve("$name.old")
    private val spare = dir.resolve("lock.spare")

    val exists
        get() = !Files.notExists(current.toPath(), NOFOLLOW_LINKS) || !Files.notExists(old.toPath(), NOFOLLOW_LINKS)

    /** An unsafe path is different from a missing or unreadable copy. */
    fun read(backup: Boolean = false): String? =
        try {
            val file = if (backup) old else current
            if (regular(file)) verified(file.readText()) else null
        } catch (unsafe: UnsafeStatePath) {
            throw unsafe
        } catch (_: IOException) {
            null
        }

    private fun verified(text: String): String? {
        val body = text.substringBeforeLast("\nend ", "")
        return body.takeIf { it.isNotEmpty() && seal(it) == text }
    }

    fun write(body: String): Boolean =
        try {
            replace(body)
            true
        } catch (_: UnsafeStatePath) {
            false
        } catch (_: IOException) {
            name == "lock" && attempt { checkSpare() } && spare.delete() && attempt { replace(body) }
        }

    private fun checkSpare() {
        if (!regular(spare)) throw UnsafeStatePath()
    }

    fun reserve() {
        if (!spare.exists()) {
            attempt { Files.write(spare.toPath(), ByteArray(RESERVE), NOFOLLOW_LINKS, WRITE, CREATE_NEW) }
        }
    }

    private fun replace(body: String) {
        val temp = dir.resolve("$name.new")
        sync(temp, seal(body))
        regular(old)
        regular(current)
        val previous = read()
        if (previous != null) {
            val copy = dir.resolve("$name.old.new")
            sync(copy, seal(previous))
            Files.move(copy.toPath(), old.toPath(), ATOMIC_MOVE)
        }
        Files.move(temp.toPath(), current.toPath(), ATOMIC_MOVE)
        FileChannel.open(dir.toPath()).use { it.force(true) }
    }

    private fun regular(file: File): Boolean {
        val path = file.toPath()
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false
        val attrs = Files.readAttributes(path, PosixFileAttributes::class.java, NOFOLLOW_LINKS)
        val writable = GROUP_WRITE in attrs.permissions() || OTHERS_WRITE in attrs.permissions()
        if (!attrs.isRegularFile || attrs.owner() != Files.getOwner(dir.toPath()) || writable) throw UnsafeStatePath()
        return true
    }

    private fun sync(
        file: File,
        data: String,
    ) {
        regular(file)
        file.outputStream().use {
            it.write(data.toByteArray())
            it.fd.sync()
        }
    }

    private fun seal(body: String): String {
        val lines = body.count { it == '\n' } + 1
        val crc = CRC32().apply { update("$body\n".toByteArray()) }.value
        return "$body\nend $lines $crc\n"
    }

    private inline fun attempt(action: () -> Unit): Boolean =
        try {
            action()
            true
        } catch (_: IOException) {
            false
        }

    private companion object {
        const val RESERVE = 256 * 1024
    }
}
