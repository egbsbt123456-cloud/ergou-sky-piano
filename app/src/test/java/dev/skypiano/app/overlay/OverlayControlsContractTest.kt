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

    @Test fun playbackButtonSwitchesBetweenStartPauseAndResume() {
        assertEquals(OverlayPlaybackAction.START, PlaybackState.IDLE.overlayPlaybackAction())
        assertEquals(OverlayPlaybackAction.START, PlaybackState.COMPLETED.overlayPlaybackAction())
        assertEquals(OverlayPlaybackAction.START, PlaybackState.ERROR.overlayPlaybackAction())
        assertEquals(OverlayPlaybackAction.PAUSE, PlaybackState.PLAYING.overlayPlaybackAction())
        assertEquals(OverlayPlaybackAction.RESUME, PlaybackState.PAUSED.overlayPlaybackAction())
        assertEquals(null, PlaybackState.PREPARING.overlayPlaybackAction())
        assertEquals(null, PlaybackState.PAUSING.overlayPlaybackAction())
        assertEquals(null, PlaybackState.STOPPING.overlayPlaybackAction())
    }

    @Test fun pausedPlaybackCanPickOnlyAfterTheLastGestureReturns() {
        assertEquals(true, PlaybackState.PAUSED.allowsSongPicker(inFlight = false))
        assertEquals(false, PlaybackState.PAUSED.allowsSongPicker(inFlight = true))
        assertEquals(false, PlaybackState.PLAYING.allowsSongPicker(inFlight = false))
        assertEquals(false, PlaybackState.STOPPING.allowsSongPicker(inFlight = false))
    }

    @Test fun changingSongAndWaitingForReadinessHaveDistinctLabels() {
        val switching = controls.copy(switchingSong = true, canStart = false)
        assertEquals("正在切换", switching.songSwitchLabel)
        assertEquals("稍候", switching.playbackButtonLabel)
        assertEquals(null, controls.songSwitchLabel)
        assertEquals("稍候", controls.copy(canStart = false).playbackButtonLabel)
        assertEquals("开始", controls.playbackButtonLabel)
    }

    @Test fun emptyOrBusyPickerRemainsTheActivePanelUntilClosed() {
        assertEquals(OverlayPanel.SONG_PICKER, controls.copy(songPicker = picker).panel)
        val busy = controls.copy(songPicker = picker.copy(isChoosing = true))
        assertEquals(OverlayPanel.SONG_PICKER, busy.panel)
        assertEquals(OverlayPanel.PLAYBACK, busy.copy(songPicker = null).panel)
    }
}
