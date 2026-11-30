package dev.skypiano.app.debug

import org.junit.Assert.*
import org.junit.Test

class CandidateLayoutValidatorTest {
    private val bounds = CandidateLayoutValidator.Bounds(left = 100f, top = 200f, right = 900f, bottom = 1600f)

    @Test fun pointsInsideBoundsAreAccepted() {
        val points = listOf(100f to 200f, 900f to 1600f, 500f to 900f)
        assertNull(CandidateLayoutValidator.validate(points, bounds))
    }

    @Test fun pointOutsideHorizontalBoundIsRejected() {
        val reason = CandidateLayoutValidator.validate(listOf(950f to 500f), bounds)
        assertNotNull(reason)
    }

    @Test fun pointOutsideVerticalBoundIsRejected() {
        val reason = CandidateLayoutValidator.validate(listOf(500f to 1700f), bounds)
        assertNotNull(reason)
    }

    @Test fun pointInsideScreenButOutsideTestAreaIsRejected() {
        // 模拟"屏幕内但越出测试区域"场景:屏幕本身远大于bounds,但候选点落在bounds之外。
        val wideScreenBounds = CandidateLayoutValidator.Bounds(0f, 0f, 1080f, 2280f)
        val pointOutsideNarrowerTestArea = listOf(50f to 50f) // 在屏幕内,但远在实际测试区域(bounds)之外
        assertNull(CandidateLayoutValidator.validate(pointOutsideNarrowerTestArea, wideScreenBounds))
        assertNotNull(CandidateLayoutValidator.validate(pointOutsideNarrowerTestArea, bounds))
    }

    @Test fun nanOrInfiniteCoordinateIsRejected() {
        assertNotNull(CandidateLayoutValidator.validate(listOf(Float.NaN to 500f), bounds))
        assertNotNull(CandidateLayoutValidator.validate(listOf(500f to Float.POSITIVE_INFINITY), bounds))
    }

    @Test fun invalidBoundsItselfIsRejected() {
        val zeroWidth = CandidateLayoutValidator.Bounds(100f, 100f, 100f, 500f)
        assertNotNull(CandidateLayoutValidator.validate(listOf(100f to 200f), zeroWidth))
        val nanBounds = CandidateLayoutValidator.Bounds(Float.NaN, 0f, 100f, 100f)
        assertNotNull(CandidateLayoutValidator.validate(listOf(50f to 50f), nanBounds))
    }

    @Test fun emptyPointListIsRejected() {
        assertNotNull(CandidateLayoutValidator.validate(emptyList(), bounds))
    }
}
