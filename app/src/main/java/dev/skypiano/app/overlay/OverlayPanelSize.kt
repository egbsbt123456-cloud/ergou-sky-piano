package dev.skypiano.app.overlay

/** Layout presets for the expanded game controls. The collapsed logo has a fixed size. */
internal enum class OverlayPanelSize(
    val label: String,
    val widthDp: Int,
    val logoDp: Int,
    val buttonDp: Int,
    val seekDp: Int,
    val textSp: Float
) {
    SMALL("小窗", 192, 36, 36, 24, 12f),
    MEDIUM("中窗", 224, 44, 40, 28, 13f),
    LARGE("大窗", 256, 52, 44, 32, 14f);

    fun next(): OverlayPanelSize = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromPreference(value: String?): OverlayPanelSize =
            entries.firstOrNull { it.name == value } ?: SMALL
    }
}
