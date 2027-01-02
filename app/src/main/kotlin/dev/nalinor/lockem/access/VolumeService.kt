package dev.nalinor.lockem.access

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import dev.nalinor.lockem.core.PersistentLockEngine
import dev.nalinor.lockem.core.PhoneKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/** System-bound only, after credential unlock. No window events, screenshots or view tree access. */
class VolumeService : AccessibilityService() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val bridge = VolumeBridge(scope, installed, ::schedule)
    private val interactive get() = getSystemService(PowerManager::class.java)?.isInteractive == true
    private val screenOff =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                bridge.onScreenOff()
            }
        }
    private val timeout =
        Runnable {
            bridge.onTimeout(SystemClock.uptimeMillis(), interactive)
        }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val at = SystemClock.uptimeMillis()
        val boot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        if (!bridge.isBound) registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        bridge.connected(boot.toLong(), at)
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val key =
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> PhoneKey.VOLUME_DOWN
                KeyEvent.KEYCODE_VOLUME_UP -> PhoneKey.VOLUME_UP
                else -> null
            }
        val action = event.action
        return if (key != null && (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP)) {
            bridge.onKey(
                KeySignal(
                    key = key,
                    down = action == KeyEvent.ACTION_DOWN,
                    repeatCount = event.repeatCount,
                    eventTime = event.eventTime,
                    canceled = event.isCanceled,
                    interactive = interactive,
                ),
            )
        } else {
            false
        }
    }

    private fun schedule(deadline: Long?) {
        main.removeCallbacks(timeout)
        deadline?.let { main.postAtTime(timeout, it) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        bridge.onScreenOff()
    }

    override fun onUnbind(intent: Intent): Boolean {
        detach()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        detach()
        scope.cancel()
        super.onDestroy()
    }

    private fun detach() {
        if (bridge.isBound) unregisterReceiver(screenOff)
        bridge.detach()
    }

    companion object {
        private val installed = MutableStateFlow<VolumeInput?>(null)

        /** The application installs its one resumed engine. Either the service or the engine can start first. */
        fun install(
            context: Context,
            engine: PersistentLockEngine,
            scope: CoroutineScope,
        ): VolumeInput {
            val vibrator = context.applicationContext.getSystemService(Vibrator::class.java)
            val effect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK)
            val input =
                VolumeInput(
                    engine = engine,
                    appScope = scope + Dispatchers.Main.immediate,
                    buzz = { vibrator?.vibrate(effect) },
                    clock = SystemFeedClock,
                )
            input.observer =
                scope.launch(Dispatchers.Main.immediate) {
                    check(installed.compareAndSet(null, input))
                    try {
                        combine(engine.daemon.connection, engine.status, engine.store.settings) { _, _, _ -> Unit }
                            .collect { input.refresh() }
                    } finally {
                        installed.compareAndSet(input, null)
                    }
                }
            return input
        }
    }
}
