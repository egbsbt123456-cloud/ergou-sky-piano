package dev.skypiano.app.overlay

import dev.skypiano.app.player.PlaybackState

/** Handle UI requests on the main thread. The host enforces the current action's safety rules. */
interface PlaybackOverlayCallbacks {
    fun onStart()
    fun onPauseOrResume()
    fun onStop()
    fun onCycleSpeed()
    fun onCalibration()
    fun onMinimizeOrRestore()
    fun onClose()
    fun onOpenSongPicker() {}
    fun onDismissSongPicker() {}
    fun onSelectSong(id: String?) {}
    fun onOpenPractice() {}
    fun onPracticeAction() {}
    fun onPracticeSpeed() {}
    fun onPracticeToggleLoop() {}
    fun onPracticeRange(edge: OverlayRangeEdge, progress: Int) {}
    fun onExitPractice() {}
    /** CLAUDE_TASK_MAIN_NAV_AND_SEEK:进度条点击/拖动松手提交一次跳转(毫秒)。 */
    fun onSeek(positionMs: Long) {}
    /** 悬浮窗精修(用户要求2026-11-29):单击Logo——未开始播放时等价于开始,已开始/已暂停时
     * 等价于暂停/继续。双击Logo走既有的 [onMinimizeOrRestore]。 */
    fun onLogoTap() {}
}

internal enum class OverlayPlaybackAction(val label: String) {
    START("开始"), PAUSE("暂停"), RESUME("继续"),
}

internal fun PlaybackState.overlayPlaybackAction(): OverlayPlaybackAction? = when (this) {
    PlaybackState.IDLE, PlaybackState.COMPLETED, PlaybackState.ERROR -> OverlayPlaybackAction.START
    PlaybackState.PLAYING -> OverlayPlaybackAction.PAUSE
    PlaybackState.PAUSED -> OverlayPlaybackAction.RESUME
    PlaybackState.PREPARING, PlaybackState.PAUSING, PlaybackState.STOPPING -> null
}

internal fun PlaybackState.allowsSongPicker(inFlight: Boolean): Boolean =
    !inFlight && (this == PlaybackState.PAUSED || overlayPlaybackAction() == OverlayPlaybackAction.START)

enum class OverlayControlsMode { GAME, TOUCH_TEST }

enum class OverlayPanel { PLAYBACK, PRACTICE, SONG_PICKER, MINIMIZED }

enum class OverlayRangeEdge { START, END }

/** Presentation data for an open picker. Null on the parent means the picker is not visible. */
data class OverlaySongPickerSnapshot(
    val choices: List<OverlaySongChoice>,
    val isChoosing: Boolean
)

data class OverlayPracticeSnapshot(
    val status: String,
    val action: String,
    val canAct: Boolean,
    val rate: String,
    val canEditLoop: Boolean,
    val loop: Boolean,
    val from: Int,
    val until: Int,
    val rangeMax: Int,
    val rangeLabel: String
)

/** Read-only state published by the host for the renderer and window manager. */
data class OverlayControlsSnapshot(
    val mode: OverlayControlsMode,
    val songName: String,
    val positionMs: Long,
    val totalMs: Long,
    val speed: Double,
    val playbackState: PlaybackState,
    val minimized: Boolean,
    val calibrationDisplayVisible: Boolean = false,
    val canStart: Boolean = true,
    val statusMessage: String? = null,
    val canPickSong: Boolean = false,
    val songPicker: OverlaySongPickerSnapshot? = null,
    val canOpenPractice: Boolean = false,
    val practice: OverlayPracticeSnapshot? = null,
    val controlMessage: String? = null,
    val canSeek: Boolean = false,
    val scoreId: String? = null,
    val scoreReady: Boolean = false,
    val hasPlaybackPosition: Boolean = false,
    val switchingSong: Boolean = false
) {
    internal val songSwitchLabel: String? get() = "正在切换".takeIf { switchingSong }

    internal val playbackButtonLabel: String
        get() = if (switchingSong) "稍候"
        else if (mode == OverlayControlsMode.GAME) playbackState.overlayPlaybackAction()?.label
            ?.takeUnless { it == "开始" && !canStart } ?: "稍候"
        else "停止"

    val panel: OverlayPanel
        get() = when {
            minimized -> OverlayPanel.MINIMIZED
            songPicker != null -> OverlayPanel.SONG_PICKER
            practice != null -> OverlayPanel.PRACTICE
            else -> OverlayPanel.PLAYBACK
        }
}
