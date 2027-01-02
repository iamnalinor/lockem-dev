package dev.nalinor.lockem.core

enum class LogLevel { INFO, WARNING, ERROR }

enum class LogPart { LOCK, DAEMON, ADB, OWNER, ROOT, ACCESSIBILITY, SETUP, NOTIFY, RESCUE }

/** Everything that can be in the log. Every step adds its own events here. */
enum class LogEvent {
    LOCKED,
    UNLOCKED,
    LOCK_REFUSED,
    HIDE_FAILED,
    RETURN_FAILED,
    RETURN_PENDING,
    RESUMED,
    STATE_FILE_DAMAGED,
    STATE_NOT_SAVED,
    EXTRA_FAILED,
    SETTING_NOT_RESTORED,
    DAEMON_STARTED,
    DAEMON_CONNECTED,
    DAEMON_LOST,
    DAEMON_ACTED_ALONE,
    DAEMON_BROKE_PROTOCOL,
    DAEMON_UNTRUSTED,

    /** The daemon did not reach the app. */
    DAEMON_COULD_NOT_CALL,

    /** Another program holds the volume and power keys. */
    DAEMON_KEYS_TAKEN,
    DAEMON_LIST_FULL,
    DAEMON_COMMAND_TIMEOUT,

    /** The daemon sent an event this version does not know. The code is still useful. */
    DAEMON_UNKNOWN_EVENT,
}

/**
 * The log the person can copy and share. It is kept for 7 days.
 *
 * There is no place for a text, so app names, combos and Android's answers cannot get in. Classes
 * that carry them hide them in `toString`, but objects are not logged at all.
 */
fun interface EventLog {
    /** [code] is a number such as errno, an exit code or a count. Does not block and does not throw. */
    fun write(
        level: LogLevel,
        part: LogPart,
        event: LogEvent,
        code: Int? = null,
    )
}
