package dev.nalinor.lockem.ui.components

enum class ButtonKind {
    /** The one thing this screen is for. */
    Primary,
    Secondary,

    /** Only reset and forced removal: nothing else may have a red outline. */
    Danger,
}
