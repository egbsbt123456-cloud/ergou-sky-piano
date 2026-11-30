package dev.skypiano.app.overlay

import dev.skypiano.app.player.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayControlsContractTest {
    private val controls = OverlayControlsSnapshot(
        mode = OverlayControlsMode.GAME,
        songName = "示例",
        positionMs = 0,
        totalMs = 0,
        speed = 1.0,
        playbackState = PlaybackState.IDLE,
        minimized = false
    )
    private val practice = OverlayPracticeSnapshot(
        status = "准备", action = "开始", canAct = true, rate = "0.25×",
        canEditLoop = true, loop = true, from = 0, until = 1000, rangeMax = 1000, rangeLabel = "0–10 秒"
    )
    private val picker = OverlaySongPickerSnapshot(emptyList(), isChoosing = false)

    @Test fun resolvesCollapsedPickerPracticeAndPlaybackInDisplayOrder() {
        assertEquals(OverlayPanel.PLAYBACK, controls.panel)
        assertEquals(OverlayPanel.PRACTICE, controls.copy(practice = practice).panel)
        assertEquals(OverlayPanel.SONG_PICKER, controls.copy(practice = practice, songPicker = picker).panel)
        assertEquals(OverlayPanel.MINIMIZED, controls.copy(
            minimized = true, practice = practice, songPicker = picker
        ).panel)
    }

    @Test fun emptyOrBusyPickerRemainsTheActivePanelUntilClosed() {
        assertEquals(OverlayPanel.SONG_PICKER, controls.copy(songPicker = picker).panel)
        val busy = controls.copy(songPicker = picker.copy(isChoosing = true))
        assertEquals(OverlayPanel.SONG_PICKER, busy.panel)
        assertEquals(OverlayPanel.PLAYBACK, busy.copy(songPicker = null).panel)
    }
}
