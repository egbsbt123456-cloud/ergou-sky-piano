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
    SMALL("小窗", 184, 34, 34, 22, 12f),
    MEDIUM("中窗", 210, 40, 37, 25, 13f),
    LARGE("大窗", 234, 46, 40, 28, 14f);

    fun next(): OverlayPanelSize = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromPreference(value: String?): OverlayPanelSize =
            entries.firstOrNull { it.name == value } ?: SMALL
    }
}
