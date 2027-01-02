package dev.nalinor.lockem.core

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Reads and clears queue behind earlier writes, including writes from a previous instance. */
class FileEventLog(
    files: File,
) : EventLog {
    private val dir = files.resolve("log")

    override fun write(
        level: LogLevel,
        part: LogPart,
        event: LogEvent,
        code: Int?,
    ) {
        val time = LocalDateTime.now()
        executor.execute {
            try {
                retainedDays()
                val reason = code?.let { " $it" }.orEmpty()
                dir.resolve(time.toLocalDate().toString()).appendText("$time $level $part $event$reason\n")
            } catch (_: IOException) {
                // Logs cannot block recovery on a full disk.
            }
        }
    }

    suspend fun read(): String = withContext(dispatcher) { retainedDays().joinToString("") { it.readText() } }

    suspend fun clear(): Boolean = withContext(dispatcher) { retainedDays().map { it.delete() }.all { it } }

    private fun retainedDays(): List<File> {
        dir.mkdirs()
        val today = LocalDate.now()
        val keep = (0L until DAYS).map { today.minusDays(it).toString() }
        val days = dir.listFiles().orEmpty()
        days.filter { it.name !in keep }.forEach { it.delete() }
        return days.filter { it.name in keep }.sortedBy { it.name }
    }

    private companion object {
        const val DAYS = 7L
        val executor: ExecutorService = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
    }
}
