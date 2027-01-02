package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.fake.FakeDaemonClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DaemonKeeperTest {
    private val client = FakeDaemonClient()
    private var mode: Mode? = Mode.LIGHT

    private data class Call(
        val time: Long,
        val replace: Boolean,
    )

    /** Records the calls. [answer] gets the number of the call, from 0. It may take time. */
    private class ScriptedStarter(
        private val scope: TestScope,
    ) : DaemonStarter {
        val calls = mutableListOf<Call>()
        var answer: suspend (Int) -> AccessProblem? = { null }

        override suspend fun start(replace: Boolean): AccessProblem? {
            calls += Call(scope.currentTime, replace)
            return answer(calls.lastIndex)
        }

        override suspend fun trust(): AccessProblem? = error("The keeper never changes the trust")
    }

    private class Rig(
        val keeper: DaemonKeeper,
        val starter: ScriptedStarter,
        var job: Job? = null,
    ) {
        val calls get() = starter.calls
        val times get() = starter.calls.map { it.time }
        val problem get() = keeper.problem.value
    }

    private fun TestScope.rig(): Rig {
        val starter = ScriptedStarter(this)
        return Rig(DaemonKeeper(client, starter) { mode }, starter)
    }

    private fun TestScope.running(script: suspend (Int) -> AccessProblem? = { null }): Rig {
        val rig = rig()
        rig.starter.answer = script
        start(rig)
        return rig
    }

    private fun TestScope.start(rig: Rig) {
        rig.job = backgroundScope.launch { rig.keeper.run() }
        runCurrent()
    }

    private fun TestScope.passes(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun TestScope.passesUntil(time: Long) = passes(time - currentTime)

    private fun TestScope.connect(
        ability: DaemonAbility = DaemonAbility.FULL,
        of: Mode = Mode.LIGHT,
    ) {
        client.connect(ability, hasKeys = true, mode = of)
        runCurrent()
    }

    private fun TestScope.lose() {
        client.disconnect()
        runCurrent()
    }

    private fun TestScope.wake(rig: Rig) {
        rig.keeper.wakeUp()
        runCurrent()
    }

    private fun TestScope.settling(rig: Rig): Job {
        val job = backgroundScope.launch { rig.keeper.settle() }
        runCurrent()
        return job
    }

    private val lost: suspend (Int) -> AccessProblem? = { AccessProblem.CONNECTION_LOST }

    @Test
    fun firstAttemptIsFiveSecondsAfterTheStart() =
        runTest {
            val rig = running()
            passes(4_999)
            assertEquals(emptyList<Call>(), rig.calls)
            assertNull(rig.problem)
            passes(1)
            assertEquals(listOf(Call(5_000, false)), rig.calls)
        }

    @Test
    fun aDaemonThatComesByItselfNeedsNoAttempt() =
        runTest {
            val rig = running()
            passes(3_000)
            connect()
            passes(600_000)
            assertEquals(emptyList<Call>(), rig.calls)
        }

    @Test
    fun aDaemonThatIsThereNeedsNoAttempt() =
        runTest {
            connect()
            val rig = running()
            passes(600_000)
            assertEquals(emptyList<Call>(), rig.calls)
        }

    @Test
    fun readyDuringTheWaitEndsTheSeries() =
        runTest {
            val rig = running()
            passes(14_999)
            connect()
            passes(600_000)
            assertEquals(listOf(5_000L), rig.times)
            assertNull(rig.problem)
        }

    @Test
    fun aQuietStarterIsNotSuccess() =
        runTest {
            val rig = running()
            passesUntil(14_999)
            assertEquals(1, rig.calls.size)
            passes(1)
            assertEquals(Call(15_000, true), rig.calls.last())
            passesUntil(44_999)
            assertNull(rig.problem)
            passes(1)
            assertEquals(AccessProblem.DAEMON_FAILED, rig.problem)
        }

    @Test
    fun theSeriesHasThreeAttemptsAndThenNothing() =
        runTest {
            val rig = running(lost)
            passes(3_600_000)
            assertEquals(listOf(5_000L, 30_000L, 120_000L), rig.times)
            assertTrue(rig.calls.none { it.replace })
            assertEquals(AccessProblem.CONNECTION_LOST, rig.problem)
        }

    @Test
    fun aLongAttemptPutsOffTheNextOneWithoutOverlap() =
        runTest {
            var isBusy = false
            val rig =
                running {
                    assertFalse(isBusy)
                    isBusy = true
                    delay(if (it == 0) 40_000 else 100_000)
                    isBusy = false
                    AccessProblem.DAEMON_FAILED
                }
            passes(3_600_000)
            assertEquals(listOf(5_000L, 45_000L, 145_000L), rig.times)
        }

    @Test
    fun aProblemForThePersonEndsTheSeries() {
        val hopeless = AccessProblem.entries - setOf(AccessProblem.CONNECTION_LOST, AccessProblem.DAEMON_FAILED)
        assertEquals(6, hopeless.size)
        for (problem in hopeless) {
            runTest {
                val rig = running { problem }
                passes(3_600_000)
                assertEquals(listOf(5_000L), rig.times)
                assertEquals(problem, rig.problem)
            }
        }
    }

    @Test
    fun aProblemOfTheSecondCallCountsTheSameWay() =
        runTest {
            val rig = running { if (it == 0) null else AccessProblem.NETWORK_NOT_ALLOWED }
            passes(3_600_000)
            assertEquals(listOf(Call(5_000, false), Call(15_000, true)), rig.calls)
            assertEquals(AccessProblem.NETWORK_NOT_ALLOWED, rig.problem)
        }

    @Test
    fun readyClearsTheProblemAtAnyTime() =
        runTest {
            val rig = running { AccessProblem.NO_WIFI }
            passes(600_000)
            connect()
            assertNull(rig.problem)
        }

    @Test
    fun noProblemWhenTheDaemonCameWhileTheStarterFailed() =
        runTest {
            val rig =
                running {
                    delay(1_000)
                    AccessProblem.CONNECTION_LOST
                }
            passesUntil(5_500)
            connect()
            passes(600_000)
            assertNull(rig.problem)
            assertEquals(1, rig.calls.size)
        }

    @Test
    fun noAttemptWithoutAMode() =
        runTest {
            mode = null
            val rig = running()
            passes(600_000)
            wake(rig)
            passes(600_000)
            assertEquals(emptyList<Call>(), rig.calls)
            mode = Mode.LIGHT
            passes(600_000)
            assertEquals(emptyList<Call>(), rig.calls)
            wake(rig)
            assertEquals(Call(1_800_000, false), rig.calls.single())
        }

    @Test
    fun noReplaceWhenTheModeIsGoneDuringTheWait() =
        runTest {
            val rig = running()
            passes(6_000)
            mode = null
            passes(600_000)
            assertEquals(listOf(5_000L), rig.times)
            assertNull(rig.problem)
        }

    @Test
    fun aDaemonThatReturnsAnotherModeIsLeftAlone() =
        runTest {
            connect(DaemonAbility.RETURN_ONLY, of = Mode.FULL)
            val rig = running()
            passes(600_000)
            wake(rig)
            passes(600_000)
            assertEquals(emptyList<Call>(), rig.calls)
        }

    @Test
    fun noReplaceWhenAReturnOfAnotherModeArrivesDuringTheWait() =
        runTest {
            val rig = running()
            passes(6_000)
            connect(DaemonAbility.RETURN_ONLY, of = Mode.FULL)
            passes(20_000)
            assertEquals(listOf(5_000L), rig.times)
        }

    @Test
    fun theDaemonIsStartedWhenTheReturnOfAnotherModeIsOver() =
        runTest {
            connect(DaemonAbility.RETURN_ONLY, of = Mode.FULL)
            val rig = running(lost)
            passes(600_000)
            lose()
            passes(15_000)
            assertEquals(listOf(615_000L), rig.times)
        }

    @Test
    fun aDaemonOfAnotherVersionIsReplaced() =
        runTest {
            connect(DaemonAbility.RETURN_ONLY)
            val rig = running()
            passesUntil(34_999)
            assertEquals(listOf(Call(5_000, true)), rig.calls)
            assertNull(rig.problem)
            passes(1)
            assertEquals(AccessProblem.DAEMON_FAILED, rig.problem)
            passes(600_000)
            assertEquals(listOf(Call(5_000, true), Call(35_000, true), Call(120_000, true)), rig.calls)
        }

    @Test
    fun aFullDaemonOfAPreviousModeIsNotSuccess() =
        runTest {
            connect(of = Mode.FULL)
            val rig = running()
            passes(5_000)
            assertEquals(listOf(Call(5_000, false)), rig.calls)
        }

    @Test
    fun aLostDaemonGetsFifteenSeconds() =
        runTest {
            val rig = running(lost)
            connect()
            passes(100_000)
            lose()
            passes(14_999)
            assertEquals(emptyList<Call>(), rig.calls)
            passes(600_000)
            assertEquals(listOf(115_000L, 130_000L, 220_000L), rig.times)
        }

    @Test
    fun aLossAfterAnAttemptThatWorkedStartsANewSeries() =
        runTest {
            val rig = running()
            passes(6_000)
            connect()
            passes(1_000)
            lose()
            passes(15_000)
            assertEquals(listOf(5_000L, 22_000L), rig.times)
        }

    @Test
    fun aLossWhileTheStarterRunsStartsANewSeriesAfterIt() =
        runTest {
            val rig =
                running {
                    delay(20_000)
                    null
                }
            passes(6_000)
            connect()
            passes(1_000)
            lose()
            passesUntil(39_999)
            assertEquals(listOf(Call(5_000, false)), rig.calls)
            passes(1)
            assertEquals(Call(40_000, false), rig.calls.last())
            assertNull(rig.problem)
        }

    @Test
    fun wakeUpTriesAtOnceAndBeginsTheSeriesAgain() =
        runTest {
            val rig = running(lost)
            passes(10_000)
            wake(rig)
            passes(600_000)
            assertEquals(listOf(5_000L, 10_000L, 40_000L, 130_000L), rig.times)
        }

    @Test
    fun wakeUpAfterAFinishedSeries() =
        runTest {
            val rig = running { AccessProblem.NO_WIFI }
            passes(500_000)
            wake(rig)
            assertEquals(listOf(5_000L, 500_000L), rig.times)
        }

    @Test
    fun wakeUpsDuringAnAttemptMergeAndWaitForIt() =
        runTest {
            val rig =
                running {
                    delay(10_000)
                    AccessProblem.CONNECTION_LOST
                }
            passes(6_000)
            wake(rig)
            wake(rig)
            passes(1_000)
            wake(rig)
            assertEquals(listOf(5_000L), rig.times)
            passes(600_000)
            assertEquals(listOf(5_000L, 15_000L, 45_000L, 135_000L), rig.times)
        }

    @Test
    fun wakeUpDuringTheLastAttemptIsNotLost() =
        runTest {
            val rig =
                running {
                    delay(1_000)
                    AccessProblem.NO_WIFI
                }
            passes(5_500)
            wake(rig)
            passes(600_000)
            assertEquals(listOf(5_000L, 6_000L), rig.times)
        }

    @Test
    fun wakeUpBeforeRunIsNotLost() =
        runTest {
            val rig = rig()
            rig.keeper.wakeUp()
            start(rig)
            assertEquals(listOf(0L), rig.times)
        }

    @Test
    fun wakeUpWhenReadyDoesNothing() =
        runTest {
            val rig = running()
            connect()
            wake(rig)
            passes(600_000)
            assertEquals(emptyList<Call>(), rig.calls)
            lose()
            passes(14_999)
            assertEquals(emptyList<Call>(), rig.calls)
        }

    @Test
    fun aChangedModeIsNoticedAtTheNextWakeUp() =
        runTest {
            val rig = running()
            connect()
            mode = Mode.FULL
            passes(600_000)
            assertEquals(emptyList<Call>(), rig.calls)
            wake(rig)
            assertEquals(listOf(Call(600_000, false)), rig.calls)
        }

    @Test
    fun cancellingStopsTheKeeper() =
        runTest {
            val rig =
                running {
                    delay(100_000)
                    null
                }
            passes(6_000)
            rig.job?.cancel()
            passes(600_000)
            assertTrue(rig.job?.isCompleted == true)
            assertEquals(1, rig.calls.size)
        }

    @Test
    fun anExceptionFromTheStarterIsNotCaught() {
        assertThrows(IllegalStateException::class.java) {
            runTest {
                val rig = rig()
                rig.starter.answer = { error("bug") }
                launch { rig.keeper.run() }
                passes(5_000)
            }
        }
    }

    @Test
    fun settleReturnsAtOnceWithADaemon() =
        runTest {
            connect()
            val rig = running()
            assertTrue(settling(rig).isCompleted)
        }

    @Test
    fun settleReturnsAtOnceWithoutAMode() =
        runTest {
            mode = null
            val rig = running()
            assertTrue(settling(rig).isCompleted)
        }

    @Test
    fun settleWaitsUntilTheSeriesGivesUp() =
        runTest {
            val rig = running(lost)
            val settled = settling(rig)
            passes(119_999)
            assertFalse(settled.isCompleted)
            passes(1)
            assertTrue(settled.isCompleted)
            assertEquals(3, rig.calls.size)
        }

    @Test
    fun settleReturnsWhenTheDaemonIsReady() =
        runTest {
            val rig = running()
            val settled = settling(rig)
            passes(7_000)
            assertFalse(settled.isCompleted)
            connect()
            assertTrue(settled.isCompleted)
        }

    @Test
    fun settleStartsASeriesWhenNoneIsGoing() =
        runTest {
            val rig = running { AccessProblem.NO_WIFI }
            passes(100_000)
            val settled = settling(rig)
            passes(4_999)
            assertFalse(settled.isCompleted)
            passes(1)
            assertTrue(settled.isCompleted)
            assertEquals(listOf(5_000L, 105_000L), rig.times)
            passes(600_000)
            assertEquals(2, rig.calls.size)
        }

    @Test
    fun settleBeforeRunWaitsForTheFirstSeries() =
        runTest {
            val rig = rig()
            rig.starter.answer = { AccessProblem.NO_WIFI }
            val settled = settling(rig)
            assertFalse(settled.isCompleted)
            start(rig)
            passes(5_000)
            assertTrue(settled.isCompleted)
            passes(600_000)
            assertEquals(1, rig.calls.size)
        }

    @Test
    fun settleRightAfterALossKeepsTheFifteenSeconds() =
        runTest {
            val rig = running { AccessProblem.NO_WIFI }
            connect()
            client.disconnect()
            val settled = settling(rig)
            passes(600_000)
            assertTrue(settled.isCompleted)
            assertEquals(listOf(15_000L), rig.times)
        }
}
