package dev.nalinor.lockem.core

enum class LogLevel { INFO, WARNING, ERROR }

enum class LogPart { LOCK, DAEMON, ADB, OWNER, ROOT, ACCESSIBILITY, SETUP, NOTIFY, RESCUE }

/** The log the person can copy and share. It is kept for 7 days. */
interface EventLog {
    /**
     * [event] is a constant from the code, such as `hide_failed`, and [code] a number such as errno.
     * Nothing else is accepted, so app names and combos cannot get in.
     */
    fun write(
        level: LogLevel,
        part: LogPart,
        event: String,
        code: Int? = null,
    )
}
