package dev.skypiano.app.calibration

import org.junit.Assert.*
import org.junit.Test

class GameCalibrationDefaultsTest {
    private val landscape = ScreenOrientation.LANDSCAPE
    private val official = "game:com.netease.sky:LANDSCAPE"

    @Test fun startsWithAGenericGridInLandscape() {
        val profile = GameCalibrationDefaults.editorDraft(null, official, 2000, 1000, 320, landscape, 45L)
        assertEquals(ActiveArea(400f, 150f, 1600f, 800f), profile.activeArea)
        assertEquals(CalibrationMapper.generateGrid(), profile.basePoints)
        assertEquals(15, CalibrationMapper.toKeyLayout(profile, 2000, 1000, landscape).points.size)
    }

    @Test fun projectsBothAxesIndependentlyForDifferentScreenRatios() {
        val original = GameCalibrationDefaults.editorDraft(null, official, 2800, 1260, 440, landscape, 1L)
        val resized = GameCalibrationDefaults.editorDraft(original, official, 1920, 1080, 320, landscape, 2L)
        val originalLayout = CalibrationMapper.toKeyLayout(original, 2800, 1260, landscape)
        val resizedLayout = CalibrationMapper.toKeyLayout(resized, 1920, 1080, landscape)
        assertEquals(2L, resized.createdAtMs)
        assertNull(CalibrationMapper.validateForMapping(resized))
        originalLayout.points.zip(resizedLayout.points).forEach { (from, to) ->
            assertEquals(from.x * 1920 / 2800, to.x, 0.01f)
            assertEquals(from.y * 1080 / 1260, to.y, 0.01f)
        }
    }

    @Test fun savedManualCalibrationTakesPriorityAndResetRestoresBaseline() {
        val initial = GameCalibrationDefaults.editorDraft(null, official, 1920, 1080, 320, landscape, 1L)
        val moved = CalibrationMapper.nudgeKey(CalibrationMapper.translate(initial, 30f, 40f), 7, 0.015f, -0.020f)
        assertSame(moved, GameCalibrationDefaults.editorDraft(moved, official, 1920, 1080, 380, landscape, 2L))
        assertEquals(initial, GameCalibrationDefaults.reset(moved))
    }

    @Test fun portraitUsesItsOwnGrid() {
        val profile = GameCalibrationDefaults.editorDraft(null, "game:com.netease.sky:PORTRAIT",
            1080, 1920, 320, ScreenOrientation.PORTRAIT, 5L)
        assertEquals(ActiveArea(0f, 0f, 1080f, 1920f), profile.activeArea)
        assertEquals(CalibrationMapper.generateGrid(), profile.basePoints)
    }
}
