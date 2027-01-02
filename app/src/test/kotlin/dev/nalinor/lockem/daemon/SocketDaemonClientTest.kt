package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.contract.DaemonClientContract
import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The app's side of the protocol and the daemon's, the real ones, with each other. */
class SocketDaemonClientTest : DaemonClientContract() {
    override val rig = CoreRig()
    private val client get() = rig.client
    private val ready get() = client.connection.value as DaemonConnection.Ready

    @AfterEach
    fun stopTheDaemon() = rig.close()

    @Test
    fun settingsArriveAsTheyAre() =
        runBlocking {
            val config =
                DaemonConfig(
                    revision = Long.MAX_VALUE,
                    lockCombo = ComboText("114c,114c,115h"),
                    unlockCombo = ComboText("115h(114c),114c+115c"),
                    vibrate = false,
                    autoLock = AutoLock.FIVE_MINUTES_OFF,
                    apps = setOf(A, B),
                )
            client.configure(config)
            rig.connect()
            assertEquals(config, rig.config)
            rig.disconnect()
            rig.connect()
            assertEquals(Long.MAX_VALUE, ready.revision)
        }

    @Test
    fun outcomesOfCommands() =
        runBlocking {
            rig.connect()
            client.arm(ready.session, turn = 1, ComboTarget.LOCK)
            assertEquals(HideResult.Done, client.hide(A))
            assertEquals(setOf(A), rig.held)
            rig.failures[A] = HideResult.Failed("Shell cannot change «чат» 1")
            assertEquals(HideResult.Failed("Shell cannot change «чат» 1"), client.show(Mode.LIGHT, A))
            rig.failures[A] = HideResult.Unknown
            assertEquals(HideResult.Unknown, client.show(Mode.LIGHT, A))
            assertEquals(setOf(A), rig.held)
            rig.failures[A] = HideResult.Gone
            assertEquals(HideResult.Gone, client.show(Mode.LIGHT, A))
            assertEquals(emptySet<String>(), rig.held)
            assertEquals(listOf("hide $A", "show $A", "show $A", "show $A"), rig.ran.toList())
        }

    @Test
    fun nameThatIsNotAPackageIsNotSent() =
        runBlocking {
            rig.connect()
            client.arm(ready.session, turn = 1, ComboTarget.LOCK)
            assertEquals(HideResult.Failed(null), client.hide("app.a\nhide 9 app.b"))
            assertEquals(emptyList<String>(), rig.ran.toList())
            assertEquals(HideResult.Done, client.hide(A))
        }

    @Test
    fun triggerIsRepeatedUntilItIsAcknowledged() =
        runBlocking {
            rig.connect()
            client.arm(ready.session, turn = 7, ComboTarget.BOTH)
            assertTrue(rig.fires(TriggerAction.LOCK, TriggerCause.COMBO))
            assertFalse(rig.fires(TriggerAction.LOCK, TriggerCause.COMBO))
            val trigger = withTimeout(WAIT_MS) { client.events.first() } as DaemonEvent.Trigger
            assertEquals(7L, trigger.turn)
            assertEquals(TriggerAction.LOCK, trigger.action)
            rig.disconnect()
            rig.connect()
            val repeated = withTimeout(WAIT_MS) { client.events.first() } as DaemonEvent.Trigger
            assertEquals(ready.session, repeated.session)
            assertEquals(trigger.copy(session = ready.session), repeated)
            client.acknowledge(trigger.id)
            client.arm(ready.session, turn = 8, ComboTarget.LOCK)
            assertTrue(rig.fires(TriggerAction.LOCK, TriggerCause.COMBO))
            val next = withTimeout(WAIT_MS) { client.events.first() } as DaemonEvent.Trigger
            assertEquals(8L, next.turn)
            assertTrue(next.id.sequence > trigger.id.sequence)
        }

    @Test
    fun brokenSessionLeavesACommandUnknown() =
        runBlocking {
            rig.connect()
            client.arm(ready.session, turn = 1, ComboTarget.LOCK)
            rig.hangs = true
            val result = async(Dispatchers.Default) { client.hide(A) }
            rig.waitForCommand()
            rig.disconnect()
            assertEquals(HideResult.Unknown, withTimeout(WAIT_MS) { result.await() })
            assertEquals(setOf(A), rig.held)
        }

    @Test
    fun stoppedDaemonIsGone() =
        runBlocking {
            rig.connect()
            client.arm(ready.session, turn = 1, ComboTarget.LOCK)
            client.hide(A)
            assertEquals(StopResult.Stopped, client.stop(force = false))
            assertEquals(DaemonConnection.Off(), client.connection.value)
            assertEquals(listOf("hide $A", "show $A"), rig.ran.toList())
            rig.waitForExit()
        }

    @Test
    fun daemonOfAnotherModeLeavesWhenItHasReturnedEverything() =
        runBlocking {
            rig.connect()
            client.keep(ready.session, setOf(A))
            assertEquals(setOf(A), rig.held)
            rig.disconnect()
            rig.connect(DaemonAbility.RETURN_ONLY)
            assertEquals(DaemonAbility.RETURN_ONLY, ready.ability)
            assertEquals(setOf(A, HELD), ready.held)
            assertEquals(HideResult.Done, client.show(Mode.LIGHT, A))
            assertEquals(DaemonAbility.RETURN_ONLY, ready.ability)
            assertEquals(HideResult.Done, client.show(Mode.LIGHT, HELD))
            rig.waitForExit()
        }

    @Test
    fun grabIsAcceptedAndCanBeSwitchedOff() =
        runBlocking {
            rig.connect()
            client.setFeed(KeyFeed.GRAB)
            client.setFeed(KeyFeed.OFF)
            client.arm(ready.session, turn = 1, ComboTarget.LOCK)
            assertEquals(HideResult.Done, client.hide(A))
        }

    @Test
    fun manyAppsFitInOneSession() =
        runBlocking {
            val apps = (1..MANY).map { "app.number$it.${"long".repeat(LONG)}" }.toSet()
            client.configure(CONFIG.copy(apps = apps))
            rig.connect()
            client.keep(ready.session, apps)
            assertEquals(apps, rig.held)
            assertEquals(apps, rig.config?.apps)
            rig.disconnect()
            rig.connect()
            assertEquals(apps, ready.held)
            assertEquals(listOf(ready), client.connection.take(1).toList())
        }

    private companion object {
        const val A = "app.a"
        const val B = "app.b"

        /** What [CoreRig] gives to a daemon of another mode. */
        const val HELD = "app.held"
        const val WAIT_MS = 10_000L

        /** `PROTO_HELD_MAX` in `daemon/src/protocol.h`. */
        const val MANY = 1000
        const val LONG = 55
        val CONFIG =
            DaemonConfig(
                revision = 1,
                lockCombo = null,
                unlockCombo = null,
                vibrate = true,
                autoLock = AutoLock.NEVER,
                apps = emptySet(),
            )
    }
}
