package dev.nalinor.lockem.daemon

data class Combo(
    val presses: List<ComboPress>,
) {
    fun format(): String =
        requireNotNull(ComboNative.format(ComboCodec.pack(this))) {
            "Invalid combo cannot be formatted"
        }

    fun validate(): ComboValidation = ComboCodec.decodeValidation(ComboNative.validate(ComboCodec.pack(this)))

    companion object {
        const val KEY_VOLUME_DOWN: Int = 114
        const val KEY_VOLUME_UP: Int = 115
        const val KEY_POWER: Int = 116

        const val MIN_PRESSES: Int = 3
        const val MAX_PRESSES: Int = 12

        fun parse(text: String): Combo? = ComboNative.parse(text)?.let(ComboCodec::unpack)
    }
}

enum class ComboKeyKind {
    CLICK,
    HOLD,
}

data class ComboPress(
    val keyCode: Int,
    val kind: ComboKeyKind,
    val depth: Int,
    val withPrevious: Boolean,
)

enum class ComboValidationError {
    TOO_SHORT,
    TOO_LONG,
    INVALID,
}

enum class ComboValidationWarning {
    SAME_KEY_CLICKS,
    SCREENSHOT,
}

data class ComboValidation(
    val errors: Set<ComboValidationError>,
    val warnings: Set<ComboValidationWarning>,
) {
    val isValid: Boolean
        get() = errors.isEmpty()
}

enum class ComboEvent {
    NONE,
    MATCH,
    RECORDED,
    TOO_LONG,
}
