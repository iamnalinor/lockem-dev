package dev.nalinor.lockem.daemon

import java.io.Closeable

class ComboRecognizer : Closeable {
    private var nativeHandle: Long =
        ComboNative.create().also { handle ->
            check(handle != 0L) { "Failed to allocate native combo recognizer" }
        }

    private fun requireHandle(): Long {
        val handle = nativeHandle
        check(handle != 0L) { "ComboRecognizer is closed" }
        return handle
    }

    fun reset() {
        ComboNative.reset(requireHandle())
    }

    fun setTarget(target: Combo?) {
        ComboNative.setTarget(requireHandle(), target?.let(ComboCodec::pack))
    }

    fun startRecording() {
        ComboNative.startRecording(requireHandle())
    }

    fun feed(
        timeMs: Long,
        keyCode: Int,
        isDown: Boolean,
    ): ComboEvent = ComboCodec.decodeEvent(ComboNative.feed(requireHandle(), timeMs, keyCode, isDown))

    fun recordedCombo(): Combo = ComboCodec.unpack(ComboNative.recorded(requireHandle()))

    override fun close() {
        val handle = nativeHandle
        if (handle != 0L) {
            nativeHandle = 0L
            ComboNative.destroy(handle)
        }
    }
}
