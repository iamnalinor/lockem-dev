package dev.nalinor.lockem.contract

import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonClient
import dev.nalinor.lockem.daemon.DaemonConfig
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.DaemonEvent
import dev.nalinor.lockem.daemon.StopResult
import dev.nalinor.lockem.daemon.TriggerAction
import dev.nalinor.lockem.daemon.TriggerCause
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The daemon at the other end of a [DaemonClient]. The methods return when the client knows. */
interface DaemonRig {
    val client: DaemonClient

    /** What the daemon still has to return. */
    val held: Set<String>

    /** What the daemon got with [DaemonClient.configure]. */
    val config: DaemonConfig?
    val failures: MutableMap<String, HideResult>

    fun connect(ability: DaemonAbility = DaemonAbility.FULL)

    fun disconnect()

    /** Returns false when the daemon does not listen to this. */
    fun fires(
        action: TriggerAction,
        cause: TriggerCause,
    ): Boolean
}

/** What every [DaemonClient] does, the fake one and the real one of step 6. */
abstract class DaemonClientContract {
    protected abstract val rig: DaemonRig
    private val client get() = rig.client
    private val session get() = (client.connection.value as DaemonConnection.Ready).session

    @Test
    fun slowCollectorSeesTheSecondOfTwoEqualGreetings() =
        runBlocking<Unit> {
            val sessions =
                async {
                    client.connection
                        .filterIsInstance<DaemonConnection.Ready>()
                        .map { it.session }
                        .take(2)
                        .toList()
                }
            rig.connect()
            yield()
            rig.disconnect()
            rig.connect()
            yield()
            assertTrue(sessions.isCompleted)
            assertEquals(2, sessions.await().toSet().size)
            sessions.cancel()
        }

    @Test
    fun callsOfThePreviousSessionAreDropped() =
        runBlocking<Unit> {
            rig.connect()
            val previous = session
            rig.disconnect()
            rig.connect()
            client.keep(previous, setOf(A))
            client.arm(previous, turn = 1, ComboTarget.LOCK)
            assertEquals(emptySet<String>(), rig.held)
            assertFalse(rig.fires(TriggerAction.LOCK, TriggerCause.COMBO))
            assertEquals(HideResult.NoAccess, client.hide(A))
        }

    @Test
    fun anEventThatWaitedKeepsTheSessionItCameFrom() =
        runBlocking<Unit> {
            rig.connect()
            val previous = session
            client.arm(previous, turn = 1, ComboTarget.LOCK)
            assertTrue(rig.fires(TriggerAction.LOCK, TriggerCause.COMBO))
            rig.disconnect()
            rig.connect()
            val trigger = client.events.filterIsInstance<DaemonEvent.Trigger>().first()
            assertEquals(previous, trigger.session)
            assertEquals(Mode.LIGHT, trigger.mode)
            assertNotEquals(session, trigger.session)
        }

    @Test
    fun nothingIsHiddenBeforeTheSessionIsArmed() =
        runBlocking<Unit> {
            rig.connect()
            assertEquals(HideResult.NoAccess, client.hide(A))
            assertEquals(HideResult.Done, client.show(Mode.LIGHT, A))
            client.arm(session, turn = 1, ComboTarget.NONE)
            assertEquals(HideResult.Done, client.hide(A))
        }

    @Test
    fun daemonThatOnlyReturnsGetsNoSettings() =
        runBlocking<Unit> {
            client.configure(CONFIG)
            rig.connect(DaemonAbility.RETURN_ONLY)
            assertNull(rig.config)
            client.configure(CONFIG.copy(revision = 2))
            assertNull(rig.config)
            client.arm(session, turn = 1, ComboTarget.LOCK)
            assertEquals(HideResult.NoAccess, client.hide(A))
            assertFalse(rig.fires(TriggerAction.LOCK, TriggerCause.COMBO))
            rig.disconnect()
            rig.connect()
            assertEquals(CONFIG.copy(revision = 2), rig.config)
        }

    @Test
    fun returnOnlyNeverFiresALockEvenAfterAFullSession() =
        runBlocking<Unit> {
            rig.connect()
            client.arm(session, turn = 1, ComboTarget.LOCK)
            rig.disconnect()
            rig.connect(DaemonAbility.RETURN_ONLY)
            assertFalse(rig.fires(TriggerAction.LOCK, TriggerCause.COMBO))
            client.arm(session, turn = 2, ComboTarget.LOCK)
            assertFalse(rig.fires(TriggerAction.LOCK, TriggerCause.AUTO))
            client.arm(session, turn = 2, ComboTarget.BOTH)
            assertFalse(rig.fires(TriggerAction.LOCK, TriggerCause.COMBO))
            client.arm(session, turn = 2, ComboTarget.UNLOCK)
            assertTrue(rig.fires(TriggerAction.UNLOCK, TriggerCause.COMBO))
        }

    @Test
    fun autoLockWorksOnlyWhileEverythingIsInView() =
        runBlocking<Unit> {
            rig.connect()
            client.arm(session, turn = 1, ComboTarget.BOTH)
            assertFalse(rig.fires(TriggerAction.LOCK, TriggerCause.AUTO))
            client.arm(session, turn = 1, ComboTarget.LOCK)
            assertTrue(rig.fires(TriggerAction.LOCK, TriggerCause.AUTO))
        }

    @Test
    fun recoveryDoesNotWaitForATarget() =
        runBlocking<Unit> {
            rig.connect()
            client.arm(session, turn = 1, ComboTarget.NONE)
            assertTrue(rig.fires(TriggerAction.UNLOCK, TriggerCause.COMPUTER))
        }

    @Test
    fun daemonThatStaysNamesWhatIsLeft() =
        runBlocking<Unit> {
            rig.connect()
            client.keep(session, setOf(A, B))
            assertEquals(HideResult.NoAccess, client.show(Mode.ROOT, A))
            assertEquals(setOf(A, B), rig.held)
            rig.failures[A] = HideResult.Failed(null)
            assertEquals(StopResult.HoldsApps(Mode.LIGHT, setOf(A)), client.stop(force = false))
            assertTrue(client.connection.value is DaemonConnection.Ready)
            assertEquals(setOf(A), rig.held)
            rig.disconnect()
            rig.connect()
            assertEquals(setOf(A), (client.connection.value as DaemonConnection.Ready).held)
            assertEquals(StopResult.Stopped, client.stop(force = true))
        }

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
        val CONFIG =
            DaemonConfig(
                revision = 1,
                lockCombo = null,
                unlockCombo = null,
                vibrate = true,
                autoLock = AutoLock.NEVER,
                apps = setOf(A),
            )
    }
}
