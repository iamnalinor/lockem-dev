package dev.nalinor.lockem.access

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import dev.nalinor.lockem.R
import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.KeySource
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.PersistentLockEngine
import dev.nalinor.lockem.core.PhoneKey
import dev.nalinor.lockem.core.SettingsUpdate
import dev.nalinor.lockem.core.connected
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.fake.FakeAppCatalog
import dev.nalinor.lockem.fake.FakeDaemonClient
import dev.nalinor.lockem.fake.FakeHider
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** No UiAutomation connection: Android would suspend the service being tested. */
class VolumeProbe : Instrumentation() {
    private val daemon = FakeDaemonClient()
    private val phone = FakeHider(setOf("app.a"))
    private val keys = Channel<KeyChange>(Channel.UNLIMITED)
    private lateinit var scenario: String

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        scenario = requireNotNull(arguments.getString("scenario"))
        start()
    }

    override fun onStart() {
        runCatching {
            runBlocking(Dispatchers.Main.immediate) { withTimeout(30_000L) { exercise() } }
        }.onSuccess {
            finish(Activity.RESULT_OK, Bundle())
        }.onFailure {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("error", it.stackTraceToString()) })
        }
    }

    private suspend fun exercise() =
        kotlinx.coroutines.coroutineScope {
            val engine = lockedEngine()
            if (scenario == "seed") return@coroutineScope
            val manager = checkNotNull(targetContext.getSystemService(AccessibilityManager::class.java))
            val service =
                manager.installedAccessibilityServiceList.single {
                    val info = it.resolveInfo.serviceInfo
                    info.packageName == targetContext.packageName && info.name == VolumeService::class.java.name
                }
            check(service.capabilities == AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS)
            check(service.eventTypes == 0)
            val input = VolumeService.install(targetContext, engine, this)
            val reader = launch { input.keys.collect { keys.send(it) } }
            try {
                input.setFeed(KeyFeed.WATCH, mute = false)
                if (scenario != "reboot") signal("enable")
                input.source.first { it == KeySource.ACCESSIBILITY }
                val boundAt = SystemClock.uptimeMillis()
                signal("bound")
                if (scenario == "combo") switchSources(input, engine) else hold(engine, boundAt, manager)
                if (scenario == "early") {
                    val label = service.resolveInfo.loadLabel(targetContext.packageManager).toString()
                    check(label == targetContext.getString(R.string.system_name)) { "Unexpected label: $label" }
                }
            } finally {
                reader.cancel()
                input.close()
            }
        }

    private suspend fun lockedEngine(): PersistentLockEngine {
        val catalog = FakeAppCatalog().apply { roles["app.a"] = Protection.NONE }
        daemon.connect()
        val engine =
            PersistentLockEngine.open(targetContext.filesDir, catalog, mapOf(Mode.LIGHT to phone), daemon)
        if (scenario == "idle" || scenario == "reboot") {
            daemon.disconnect()
            phone.apps["app.a"] = Presence.HIDDEN
            engine.resumeInterrupted()
            check(engine.status.value.state == LockState.LOCKED)
            check(engine.status.value.held == setOf("app.a"))
            return engine
        }
        val saved =
            engine.store.update {
                it.copy(
                    mode = Mode.LIGHT,
                    apps = listOf("app.a"),
                    setupDone = true,
                    lockCombo = ComboText("115c,115c,115c"),
                    unlockCombo = ComboText("114c,114c,114c"),
                )
            }
        check(saved == SettingsUpdate.SAVED)
        check(engine.lock(LockReason.BUTTON) == LockReport.Completed)
        daemon.disconnect()
        return engine
    }

    private suspend fun switchSources(
        input: VolumeInput,
        engine: PersistentLockEngine,
    ) {
        repeat(2) { press(PhoneKey.VOLUME_DOWN) }
        val off = CompletableDeferred<Unit>()
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    off.complete(Unit)
                }
            }
        targetContext.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        try {
            daemon.connect()
            input.source.first { it == KeySource.DAEMON }
            signal("daemon")
            off.await()
        } finally {
            targetContext.unregisterReceiver(receiver)
        }
        daemon.disconnect()
        input.source.first { it == KeySource.ACCESSIBILITY }
        signal("offline")
        press(PhoneKey.VOLUME_UP)
        check(engine.status.value.state == LockState.LOCKED)
        repeat(3) { press(PhoneKey.VOLUME_DOWN) }
        finishReturn(engine, paused = false)
    }

    private suspend fun hold(
        engine: PersistentLockEngine,
        boundAt: Long,
        manager: AccessibilityManager,
    ) {
        if (scenario != "idle") {
            val down = keys.receive()
            check(down.key == PhoneKey.VOLUME_DOWN && down.down)
            val elapsed = down.timeMs - boundAt
            when (scenario) {
                "early" -> check(elapsed in 4_000L until 5_000L) { "Down at $elapsed ms" }
                "late" -> check(elapsed in 6_001L until 7_500L) { "Down at $elapsed ms" }
                "interrupt" -> manager.interrupt()
            }
            val up = keys.receive()
            check(up.key == PhoneKey.VOLUME_DOWN && !up.down)
        }
        // The following press is strictly later than the potential recovery deadline.
        press(PhoneKey.VOLUME_UP)
        if (scenario == "early" || scenario == "interrupt" || scenario == "reboot") {
            finishReturn(engine, paused = true)
        } else {
            check(engine.status.value.state == LockState.LOCKED)
            check(!engine.status.value.paused)
            check(phone.apps["app.a"] == Presence.HIDDEN)
        }
    }

    private suspend fun finishReturn(
        engine: PersistentLockEngine,
        paused: Boolean,
    ) {
        val pending = withTimeout(5_000L) { engine.status.first { it.waitingForAccess } }
        check(pending.lastReport == LockReport.Pending(true) && pending.paused == paused)
        daemon.connect()
        engine.connected(daemon.connection.value as DaemonConnection.Ready)
        check(engine.status.value.state == LockState.UNLOCKED)
        check(engine.status.value.paused == paused)
        check(phone.apps["app.a"] == Presence.VISIBLE)
        check(phone.commands.size == 2)
    }

    private suspend fun press(key: PhoneKey): Long {
        val down = keys.receive()
        val up = keys.receive()
        check(down.key == key && down.down && up.key == key && !up.down)
        return down.timeMs
    }

    private fun signal(phase: String) {
        sendStatus(0, Bundle().apply { putString("phase", phase) })
    }
}
