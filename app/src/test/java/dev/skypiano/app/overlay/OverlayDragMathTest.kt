package dev.skypiano.app.overlay

import org.junit.Assert.*
import org.junit.Test

class OverlayDragMathTest {
    @Test fun staysWithinScreenBoundsWhenDraggedPastLeftEdge() {
        assertEquals(0, OverlayDragMath.clamp(current = 10, delta = -100, viewSize = 200, screenSize = 1080))
    }

    @Test fun staysWithinScreenBoundsWhenDraggedPastRightEdge() {
        assertEquals(880, OverlayDragMath.clamp(current = 10, delta = 10000, viewSize = 200, screenSize = 1080))
    }

    @Test fun normalDragWithinBoundsIsUnclamped() {
        assertEquals(60, OverlayDragMath.clamp(current = 50, delta = 10, viewSize = 200, screenSize = 1080))
    }

    @Test fun viewLargerThanScreenClampsToZero() {
        assertEquals(0, OverlayDragMath.clamp(current = 5, delta = 5, viewSize = 2000, screenSize = 1080))
    }

    @Test fun negativeDeltaNeverProducesNegativeCoordinate() {
        assertEquals(0, OverlayDragMath.clamp(current = 0, delta = -1, viewSize = 200, screenSize = 1080))
    }
}
