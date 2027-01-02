package dev.nalinor.lockem.daemon

import java.io.InputStream
import java.util.regex.Pattern

// The app's side of daemon/src/protocol.h, where the meaning of every message is.

internal const val PROTO_VERSION = 1

/** With the line end. */
internal const val PROTO_LINE_MAX = 1024
private const val TEXT_MAX_BYTES = 511
private const val WORD_MAX = 16
private const val FIELD_MAX = 255
private const val DELETE = 0x7F
private const val FIRST_NOT_CONTROL = 0x20

/** The other side broke the grammar, so nothing it says can be relied on. */
internal class BadLine : Exception()

/** Lines of one session. A line that the end of the stream cuts is dropped. */
internal class LineReader(
    input: InputStream,
) {
    private val input = input.buffered()
    private val buffer = ByteArray(PROTO_LINE_MAX)

    /** Returns null at the end of the stream. */
    fun next(): String? {
        var size = 0
        while (true) {
            val byte = input.read()
            if (byte < 0) return null
            if (byte == '\n'.code) return String(buffer, 0, size, Charsets.UTF_8)
            if (byte < FIRST_NOT_CONTROL || byte == DELETE || size == PROTO_LINE_MAX - 1) throw BadLine()
            buffer[size++] = byte.toByte()
        }
    }

    fun skipToEnd() {
        do {
            val line = next()
        } while (line != null)
    }
}

/** One message with its fields. Every getter checks the grammar and throws [BadLine]. */
internal class Message(
    line: String,
) {
    private val parts = line.split(' ')
    val word = parts.first()

    init {
        if (word.length !in 1..WORD_MAX || word.any { it !in 'a'..'z' && it != '-' }) throw BadLine()
    }

    fun count(expected: Int): Message = also { check(parts.size == expected + 1) }

    fun atLeast(expected: Int): Message = also { check(parts.size > expected) }

    fun text(index: Int): String =
        parts[index + 1].also { check(it.length in 1..FIELD_MAX && it.all { char -> char in '!'..'~' }) }

    fun number(
        index: Int,
        range: LongRange,
    ): Long =
        text(index)
            .takeIf { NUMBER.matcher(it).matches() }
            ?.toLongOrNull()
            ?.takeIf { it in range }
            ?: throw BadLine()

    fun flag(index: Int): Boolean = number(index, 0L..1L) == 1L

    fun packageName(index: Int): String = text(index).also { check(isPackageName(it)) }

    fun daemon(index: Int): String = text(index).also { check(DAEMON.matcher(it).matches()) }

    fun <T> oneOf(
        index: Int,
        words: Map<String, T>,
    ): T = words[text(index)] ?: throw BadLine()

    /** Android's own answer after the fields, cleaned, or null. */
    fun rest(index: Int): String? =
        parts
            .drop(index + 1)
            .joinToString(" ")
            .let(::cleanText)
            .ifBlank { null }

    private fun check(valid: Boolean) {
        if (!valid) throw BadLine()
    }

    private companion object {
        val NUMBER: Pattern = Pattern.compile("0|-?[1-9][0-9]{0,18}")
        val DAEMON: Pattern = Pattern.compile("[0-9a-f]{16}")
    }
}

private val PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9._]{0,254}")

/** A name the protocol can carry. */
internal fun isPackageName(text: String): Boolean = PACKAGE.matcher(text).matches()

private fun cleanText(text: String): String {
    val clean = text.replace('\uFFFD', ' ')
    var end = clean.length
    while (clean.substring(0, end).toByteArray().size > TEXT_MAX_BYTES) {
        end = clean.offsetByCodePoints(end, -1)
    }
    return clean.substring(0, end)
}
