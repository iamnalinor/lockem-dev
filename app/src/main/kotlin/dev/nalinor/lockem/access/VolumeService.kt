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
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.PersistentLockEngine
import dev.nalinor.lockem.core.PhoneKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** System-bound only, after credential unlock. No window events, screenshots or view tree access. */
class VolumeService : AccessibilityService() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private var binding: Job? = null
    private var input: VolumeInput? = null
    private val interactive get() = getSystemService(PowerManager::class.java)?.isInteractive == true
    private val screenOff =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                onInterrupt()
            }
        }
    private val timeout =
        Runnable {
            val current = input
            if (interactive && current != null) scope.launch { current.recover(SystemClock.uptimeMillis()) }
        }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val at = SystemClock.uptimeMillis()
        val boot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        if (binding == null) registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        binding?.cancel()
        binding =
            scope.launch {
                installed.collectLatest { current ->
                    input = current ?: return@collectLatest
                    try {
                        current.connect(boot.toLong(), at)
                        schedule(current)
                        awaitCancellation()
                    } finally {
                        main.removeCallbacks(timeout)
                        input = null
                        current.disconnect()
                    }
                }
            }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val current = input ?: return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> deliver(current, event, PhoneKey.VOLUME_DOWN)
            KeyEvent.KEYCODE_VOLUME_UP -> deliver(current, event, PhoneKey.VOLUME_UP)
            else -> false
        }
    }

    private fun deliver(
        current: VolumeInput,
        event: KeyEvent,
        key: PhoneKey,
    ): Boolean {
        current.refresh()
        if (!interactive || event.isCanceled) {
            onInterrupt()
            return false
        }
        val grab = current.grabbing
        if (event.repeatCount == 0 && (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)) {
            val change = KeyChange(event.eventTime, key, event.action == KeyEvent.ACTION_DOWN)
            if (current.volume(change) != null) scope.launch { current.performCombo() }
            schedule(current)
        }
        return grab
    }

    private fun schedule(current: VolumeInput) {
        main.removeCallbacks(timeout)
        current.deadline?.let { main.postAtTime(timeout, it) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        main.removeCallbacks(timeout)
        input?.interrupt()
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
        if (binding != null) unregisterReceiver(screenOff)
        binding?.cancel()
        binding = null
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
            val input = VolumeInput(engine) { vibrator?.vibrate(effect) }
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
