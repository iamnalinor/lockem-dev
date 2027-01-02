package dev.nalinor.lockem.daemon

internal object ComboNative {
    init {
        System.loadLibrary("lockem_combo")
    }

    external fun create(): Long

    external fun destroy(handle: Long)

    external fun reset(handle: Long)

    external fun setTarget(
        handle: Long,
        packedPresses: IntArray?,
    )

    external fun startRecording(handle: Long)

    external fun feed(
        handle: Long,
        timeMs: Long,
        keyCode: Int,
        isDown: Boolean,
    ): Int

    external fun recorded(handle: Long): IntArray

    external fun parse(text: String): IntArray?

    external fun format(packedPresses: IntArray): String?

    external fun validate(packedPresses: IntArray): Int
}

internal object ComboCodec {
    private const val PRESS_STRIDE = 4
    private const val OFFSET_KEY = 0
    private const val OFFSET_KIND = 1
    private const val OFFSET_DEPTH = 2
    private const val OFFSET_WITH_PREVIOUS = 3

    private const val EVENT_NONE = 0
    private const val EVENT_MATCH = 1
    private const val EVENT_RECORDED = 2
    private const val EVENT_TOO_LONG = 3

    private const val ERR_TOO_SHORT = 1 shl 0
    private const val ERR_TOO_LONG = 1 shl 1
    private const val WARN_SAME_KEY_CLICKS = 1 shl 2
    private const val WARN_SCREENSHOT = 1 shl 3
    private const val ERR_INVALID = 1 shl 4

    fun pack(combo: Combo): IntArray {
        val out = IntArray(combo.presses.size * PRESS_STRIDE)
        combo.presses.forEachIndexed { index, press ->
            val base = index * PRESS_STRIDE
            out[base + OFFSET_KEY] = press.keyCode
            out[base + OFFSET_KIND] = press.kind.ordinal
            out[base + OFFSET_DEPTH] = press.depth
            out[base + OFFSET_WITH_PREVIOUS] = if (press.withPrevious) 1 else 0
        }
        return out
    }

    fun unpack(packed: IntArray): Combo {
        require(packed.size % PRESS_STRIDE == 0) { "Malformed native combo buffer" }
        val count = packed.size / PRESS_STRIDE
        val presses =
            List(count) { index ->
                val base = index * PRESS_STRIDE
                val kind =
                    if (packed[base + OFFSET_KIND] == ComboKeyKind.HOLD.ordinal) {
                        ComboKeyKind.HOLD
                    } else {
                        ComboKeyKind.CLICK
                    }
                ComboPress(
                    keyCode = packed[base + OFFSET_KEY],
                    kind = kind,
                    depth = packed[base + OFFSET_DEPTH],
                    withPrevious = packed[base + OFFSET_WITH_PREVIOUS] != 0,
                )
            }
        return Combo(presses)
    }

    fun decodeEvent(code: Int): ComboEvent =
        when (code) {
            EVENT_NONE -> ComboEvent.NONE
            EVENT_MATCH -> ComboEvent.MATCH
            EVENT_RECORDED -> ComboEvent.RECORDED
            EVENT_TOO_LONG -> ComboEvent.TOO_LONG
            else -> error("Unexpected native combo event: $code")
        }

    fun decodeValidation(mask: Int): ComboValidation {
        val errors =
            buildSet {
                if ((mask and ERR_TOO_SHORT) != 0) add(ComboValidationError.TOO_SHORT)
                if ((mask and ERR_TOO_LONG) != 0) add(ComboValidationError.TOO_LONG)
                if ((mask and ERR_INVALID) != 0) add(ComboValidationError.INVALID)
            }
        val warnings =
            buildSet {
                if ((mask and WARN_SAME_KEY_CLICKS) != 0) add(ComboValidationWarning.SAME_KEY_CLICKS)
                if ((mask and WARN_SCREENSHOT) != 0) add(ComboValidationWarning.SCREENSHOT)
            }
        return ComboValidation(errors = errors, warnings = warnings)
    }
}
