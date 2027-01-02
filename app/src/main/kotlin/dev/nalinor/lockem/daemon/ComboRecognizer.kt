package dev.nalinor.lockem.daemon

import java.io.Closeable

class ComboRecognizer : Closeable {
    private val lock = Any()
    private var nativeHandle: Long =
        ComboNative.create().also { handle ->
            check(handle != 0L) { "Failed to allocate native combo recognizer" }
        }

    private fun requireHandleLocked(): Long {
        val handle = nativeHandle
        check(handle != 0L) { "ComboRecognizer is closed" }
        return handle
    }

    fun reset() {
        synchronized(lock) {
            ComboNative.reset(requireHandleLocked())
        }
    }

    fun setTarget(target: Combo?) {
        val packed = target?.let(ComboCodec::pack)
        synchronized(lock) {
            ComboNative.setTarget(requireHandleLocked(), packed)
        }
    }

    fun startRecording() {
        synchronized(lock) {
            ComboNative.startRecording(requireHandleLocked())
        }
    }

    fun feed(
        timeMs: Long,
        keyCode: Int,
        isDown: Boolean,
    ): ComboEvent =
        synchronized(lock) {
            ComboCodec.decodeEvent(ComboNative.feed(requireHandleLocked(), timeMs, keyCode, isDown))
        }

    fun recordedCombo(): Combo =
        synchronized(lock) {
            ComboCodec.unpack(ComboNative.recorded(requireHandleLocked()))
        }

    override fun close() {
        synchronized(lock) {
            val handle = nativeHandle
            if (handle != 0L) {
                nativeHandle = 0L
                ComboNative.destroy(handle)
            }
        }
    }
}
