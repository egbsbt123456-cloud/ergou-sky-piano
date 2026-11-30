package dev.skypiano.app.overlay

import org.junit.Assert.*
import org.junit.Test

class OverlayWindowSpecTest {
    @Test fun playbackControlsAreTouchableAndNotFocusable() {
        val spec = OverlayWindowSpec.specFor(OverlaySurface.PLAYBACK_CONTROLS)
        assertTrue(spec.touchable)
        assertFalse(spec.focusable)
        assertFalse(spec.mustFullyPassTouchesOnApi31Plus)
    }

    @Test fun calibrationDisplayLayerNeverTouchableAndMustPassThrough() {
        val spec = OverlayWindowSpec.specFor(OverlaySurface.CALIBRATION_DISPLAY)
        assertFalse(spec.touchable)
        assertTrue(spec.mustFullyPassTouchesOnApi31Plus)
        assertTrue(spec.allowTranslucent)
        OverlayWindowSpec.requireDisplayLayerNeverTouchable(spec, OverlaySurface.CALIBRATION_DISPLAY)
    }

    @Test fun calibrationDisplaySpecCarriesAMaxWindowAlphaForTouchPassThrough() {
        // R5 修复验证(docs/P2_CODEX_REVIEW.md):旧版本完全没有窗口 alpha 的概念,
        // 这里确认展示层确实声明了一个 <1 的上限供 Controller 去落地,而不是只靠画笔半透明。
        val spec = OverlayWindowSpec.specFor(OverlaySurface.CALIBRATION_DISPLAY)
        assertNotNull(spec.maxWindowAlphaForTouchPassThrough)
        assertTrue(spec.maxWindowAlphaForTouchPassThrough!! < 1f)
    }

    @Test fun nonDisplaySurfacesDoNotConstrainWindowAlpha() {
        val spec = OverlayWindowSpec.specFor(OverlaySurface.PLAYBACK_CONTROLS)
        assertNull(spec.maxWindowAlphaForTouchPassThrough)
    }

    @Test fun calibrationEditLayerIsTouchableForDragAndNudge() {
        val spec = OverlayWindowSpec.specFor(OverlaySurface.CALIBRATION_EDIT)
        assertTrue(spec.touchable)
    }

    @Test fun guardRejectsATouchableDisplaySpecEvenIfMisconfigured() {
        val wronglyTouchable = OverlaySpec(
            touchable = true, focusable = false, mustFullyPassTouchesOnApi31Plus = true, allowTranslucent = true
        )
        assertThrows(IllegalArgumentException::class.java) {
            OverlayWindowSpec.requireDisplayLayerNeverTouchable(wronglyTouchable, OverlaySurface.CALIBRATION_DISPLAY)
        }
    }

    @Test fun guardIsANoOpForNonDisplaySurfaces() {
        val touchable = OverlayWindowSpec.specFor(OverlaySurface.PLAYBACK_CONTROLS)
        // 不应该对非展示层抛出,哪怕它恰好是可触摸的。
        OverlayWindowSpec.requireDisplayLayerNeverTouchable(touchable, OverlaySurface.PLAYBACK_CONTROLS)
    }
    @Test fun practiceGuidePassesTouchesAndDoesNotTakeFocus() {
        val surface = OverlaySurface.PRACTICE_GUIDE
        val spec = OverlayWindowSpec.specFor(surface)
        assertFalse(spec.touchable)
        assertFalse(spec.focusable)
        assertTrue(spec.mustFullyPassTouchesOnApi31Plus)
        assertTrue(spec.maxWindowAlphaForTouchPassThrough!! <= 0.8f)
        OverlayWindowSpec.requireDisplayLayerNeverTouchable(spec, surface)
    }
}
