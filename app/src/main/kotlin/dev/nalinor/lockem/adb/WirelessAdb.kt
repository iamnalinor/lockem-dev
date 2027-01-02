package dev.nalinor.lockem.adb

import dev.nalinor.lockem.core.OriginalValues
import dev.nalinor.lockem.core.RestoreAt
import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.PrivilegedShell
import dev.nalinor.lockem.daemon.ShellLost
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** [AdbLink] over the wireless debugging of Android. [packageName] is Lockem itself. */
internal class WirelessAdb(
    private val phone: AdbPhone,
    private val originals: OriginalValues,
    private val packageName: String,
) : AdbLink {
    private val lock = Mutex()

    /** The reason is known, and nothing is left to close. */
    private class Refused(
        val problem: AccessProblem,
    ) : Exception()

    // Pairing

    override suspend fun pair(code: String): PairResult =
        lock.withLock {
            if (!phone.hasWifi) return PairResult.NO_WIFI
            val address =
                withTimeoutOrNull(SEARCH_MS) { phone.ports(PAIRING).firstOrNull() }
                    ?: return PairResult.NO_PAIRING_WINDOW
            try {
                phone.pair(address, code)
                PairResult.PAIRED
            } catch (_: WrongCode) {
                PairResult.WRONG_CODE
            } catch (_: IOException) {
                PairResult.CONNECTION_FAILED
            }
        }

    // Connecting

    override suspend fun <T> connected(block: suspend (PrivilegedShell) -> T): AdbResult<T> =
        lock.withLock {
            try {
                turnOn()?.let { throw Refused(it) }
                val wire = prepared()
                wire.use { AdbResult.Success(block(Shell(it))) }
            } catch (refused: Refused) {
                AdbResult.Failure(refused.problem)
            } catch (_: ShellLost) {
                AdbResult.Failure(AccessProblem.CONNECTION_LOST)
            }
        }

    /** Null when it is on now. */
    private suspend fun turnOn(): AccessProblem? =
        when {
            !phone.hasWifi -> AccessProblem.NO_WIFI
            phone.setting(WIRELESS) == ON -> null
            !phone.mayChangeSettings -> AccessProblem.DEBUGGING_OFF
            set(WIRELESS, ON) -> null
            else -> AccessProblem.DAEMON_FAILED
        }

    /** A connection that nothing is going to restart: every switch is already where it should be. */
    private suspend fun prepared(): AdbWire {
        val wire = connect()
        var ready = false
        try {
            ready = wire.prepare()
        } catch (_: IOException) {
            throw Refused(AccessProblem.CONNECTION_LOST)
        } finally {
            if (!ready) wire.close()
        }
        return if (ready) wire else connect()
    }

    /** False when the connection is gone, because Android has restarted its ADB. */
    private suspend fun AdbWire.prepare(): Boolean {
        if (!phone.mayChangeSettings) allowSettings()
        // Otherwise Android forgets the key after a week without a connection. Lockem works without it.
        set(KEY_LIFETIME, FOREVER)
        if (phone.setting(USB) == ON) return true
        if (!set(USB, ON)) throw Refused(AccessProblem.DAEMON_FAILED)
        // The restart takes along everything ADB has started, so the daemon must not be among it.
        withTimeoutOrNull(RESTART_MS) { while (isOpen) delay(POLL_MS) }
        return isOpen
    }

    private suspend fun AdbWire.allowSettings() {
        run("pm grant $packageName android.permission.WRITE_SECURE_SETTINGS", SETTINGS_TIMEOUT_MS)
        // Some phones refuse it even to ADB until the person allows it in the developer options.
        if (!phone.mayChangeSettings) throw Refused(AccessProblem.DAEMON_FAILED)
    }

    private suspend fun set(
        name: String,
        value: String,
    ): Boolean {
        val current = phone.setting(name)
        return current == value || originals.change(name, current, RestoreAt.RESET) { phone.change(name, value) }
    }

    /** Tries every port: after Wi-Fi came back Android announces the old one too. */
    private suspend fun connect(): AdbWire {
        var broken = false
        return withTimeoutOrNull(SEARCH_MS) {
            phone
                .ports(CONNECT)
                .mapNotNull { address ->
                    try {
                        phone.open(address)
                    } catch (_: UnknownKey) {
                        throw Refused(AccessProblem.KEY_FORGOTTEN)
                    } catch (_: IOException) {
                        broken = true
                        null
                    }
                }.firstOrNull()
        } ?: throw Refused(whyNoPort(broken))
    }

    private fun whyNoPort(broken: Boolean) =
        when {
            !phone.hasWifi -> AccessProblem.NO_WIFI

            broken -> AccessProblem.CONNECTION_LOST

            // Android asks the person about a network it does not know. While the question is open the
            // setting is on and there is no port, and a refusal turns the setting off.
            else -> AccessProblem.NETWORK_NOT_ALLOWED
        }

    private companion object {
        const val PAIRING = "_adb-tls-pairing._tcp"
        const val CONNECT = "_adb-tls-connect._tcp"

        // Names and values of Android's own settings.
        const val WIRELESS = "adb_wifi_enabled"
        const val USB = "adb_enabled"
        const val KEY_LIFETIME = "adb_allowed_connection_time"
        const val ON = "1"
        const val FOREVER = "0"

        const val SEARCH_MS = 15_000L
        const val RESTART_MS = 3_000L
        const val POLL_MS = 100L
        const val SETTINGS_TIMEOUT_MS = 20_000L
    }
}
