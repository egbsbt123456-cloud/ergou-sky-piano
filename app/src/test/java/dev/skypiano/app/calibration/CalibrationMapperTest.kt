package dev.skypiano.app.calibration

import org.junit.Assert.*
import org.junit.Test

class CalibrationMapperTest {
    private fun profile(
        width: Int = 1080, height: Int = 2280, orientation: ScreenOrientation = ScreenOrientation.PORTRAIT
    ) = CalibrationMapper.createDefaultProfile(
        id = "p1", name = "默认", screenWidthPx = width, screenHeightPx = height,
        densityDpi = 440, orientation = orientation, nowMs = 1000L
    )

    @Test fun gridGenerationCoversFifteenDistinctNormalizedPoints() {
        val grid = CalibrationMapper.generateGrid()
        assertEquals(15, grid.size)
        assertEquals(15, grid.distinct().size)
        grid.forEach { assertTrue(it.nx in 0f..1f && it.ny in 0f..1f) }
        // 第0键在第一行第一列中心,第14键在最后一行最后一列中心。
        assertEquals(0.1f, grid[0].nx, 1e-4f)
        assertEquals(1f / 6f, grid[0].ny, 1e-4f)
        assertEquals(0.9f, grid[14].nx, 1e-4f)
        assertEquals(5f / 6f, grid[14].ny, 1e-4f)
    }

    @Test fun normalizedRoundTripThroughKeyLayoutPreservesOrder() {
        val p = profile()
        val layout = CalibrationMapper.toKeyLayout(p, p.screenWidthPx, p.screenHeightPx, p.orientation)
        assertEquals(15, layout.points.size)
        assertEquals(p.screenWidthPx, layout.widthPx)
        assertEquals(p.screenHeightPx, layout.heightPx)
        // 归一化换算回来的像素中心应与原始基准点保持同一比例关系(允许半像素级钳制误差)。
        val expectedX0 = p.activeArea.left + p.basePoints[0].nx * p.activeArea.width
        assertEquals(expectedX0, layout.points[0].x, 1.5f)
    }

    @Test fun translateKeepsSizeAndClampsAtScreenEdge() {
        val p = profile()
        val moved = CalibrationMapper.translate(p, -100000f, -100000f)
        assertEquals(0f, moved.activeArea.left, 1e-3f)
        assertEquals(0f, moved.activeArea.top, 1e-3f)
        assertEquals(p.activeArea.width, moved.activeArea.width, 1e-3f)
        assertEquals(p.activeArea.height, moved.activeArea.height, 1e-3f)
        val movedFar = CalibrationMapper.translate(p, 100000f, 100000f)
        assertEquals(p.screenWidthPx - p.activeArea.width, movedFar.activeArea.left, 1e-3f)
        assertEquals(p.screenHeightPx - p.activeArea.height, movedFar.activeArea.top, 1e-3f)
    }

    @Test fun scaleXAndYAreIndependentAndUniformScaleMatchesBoth() {
        // 默认配置的有效区域会先占满整屏宽度,若直接放大1.5倍会超过屏幕物理宽度,
        // 必然被 CalibrationMapper 的边界夹紧逻辑夹回屏幕尺寸——这不是待测的场景。
        // 这里显式让有效区域留出边距,保证放大后仍在屏幕范围内,才能测到"未夹紧时"的真实缩放行为。
        val base = profile()
        val margin = 200f
        val p = base.copy(
            activeArea = ActiveArea(margin, margin, base.screenWidthPx - margin, base.screenHeightPx - margin)
        )
        val widened = CalibrationMapper.scale(p, 1.5f, 1.0f)
        assertEquals(p.activeArea.width * 1.5f, widened.activeArea.width, 1e-2f)
        assertEquals(p.activeArea.height, widened.activeArea.height, 1e-2f)
        val uniform = CalibrationMapper.scaleUniform(p, 0.5f)
        assertEquals(p.activeArea.width * 0.5f, uniform.activeArea.width, 1e-2f)
        assertEquals(p.activeArea.height * 0.5f, uniform.activeArea.height, 1e-2f)
    }

    @Test fun scaleNeverProducesZeroOrNegativeArea() {
        val p = profile()
        val collapsed = CalibrationMapper.scale(p, 0.00001f, 0.00001f)
        assertTrue(collapsed.activeArea.width >= 1f)
        assertTrue(collapsed.activeArea.height >= 1f)
        assertThrows(IllegalArgumentException::class.java) { CalibrationMapper.scale(p, -1f, 1f) }
        assertThrows(IllegalArgumentException::class.java) { CalibrationMapper.scale(p, Float.NaN, 1f) }
    }

    @Test fun perKeyNudgeOnlyAffectsThatKeyAndResetRestoresZero() {
        val p = profile()
        val nudged = CalibrationMapper.nudgeKey(p, 3, 0.02f, -0.01f)
        assertEquals(0.02f, nudged.keyOffsets[3].nx, 1e-4f)
        assertEquals(-0.01f, nudged.keyOffsets[3].ny, 1e-4f)
        (0 until KEY_COUNT).filter { it != 3 }.forEach {
            assertEquals(0f, nudged.keyOffsets[it].nx, 1e-6f)
        }
        val reset = CalibrationMapper.resetKey(nudged, 3)
        assertEquals(0f, reset.keyOffsets[3].nx, 1e-6f)
        assertEquals(0f, reset.keyOffsets[3].ny, 1e-6f)
    }

    @Test fun resetAllRestoresGridAndFullScreenArea() {
        val p = profile()
        val messed = CalibrationMapper.nudgeKey(CalibrationMapper.scale(p, 0.3f, 0.3f), 0, 0.5f, 0.5f)
        val reset = CalibrationMapper.resetAll(messed)
        assertEquals(CalibrationMapper.generateGrid(), reset.basePoints)
        assertTrue(reset.keyOffsets.all { it.nx == 0f && it.ny == 0f })
        assertEquals(0f, reset.activeArea.left, 1e-6f)
        assertEquals(p.screenWidthPx.toFloat(), reset.activeArea.right, 1e-6f)
    }

    @Test fun differentScreenSizeOrOrientationIsNotTreatedAsMatching() {
        val p = profile()
        assertTrue(CalibrationMapper.matchesScreen(p, p.screenWidthPx, p.screenHeightPx, p.orientation))
        assertFalse(CalibrationMapper.matchesScreen(p, p.screenWidthPx + 1, p.screenHeightPx, p.orientation))
        assertFalse(CalibrationMapper.matchesScreen(p, p.screenWidthPx, p.screenHeightPx + 1, p.orientation))
        assertFalse(CalibrationMapper.matchesScreen(p, p.screenWidthPx, p.screenHeightPx, ScreenOrientation.LANDSCAPE))
    }

    @Test fun densityMetadataDoesNotAffectPixelLayout() {
        val p = profile()
        val changed = p.copy(densityDpi = p.densityDpi + 1)
        val before = CalibrationMapper.toKeyLayout(p, p.screenWidthPx, p.screenHeightPx, p.orientation)
        val after = CalibrationMapper.toKeyLayout(changed, p.screenWidthPx, p.screenHeightPx, p.orientation)
        assertEquals(before, after)
    }

    @Test fun toKeyLayoutRejectsMismatchedScreen() {
        val p = profile()
        assertThrows(CalibrationMappingException::class.java) {
            CalibrationMapper.toKeyLayout(p, p.screenWidthPx + 50, p.screenHeightPx, p.orientation)
        }
    }

    @Test fun toKeyLayoutRejectsCallerClaimingWrongCurrentOrientation() {
        // R9 修复验证:旧版本 toKeyLayout 没有方向参数,内部拿 profile.orientation 跟自己比较恒为真。
        // 现在调用方必须传入独立测得的当前方向,这里验证尺寸相同但方向冒充错误时会被拒绝。
        val p = profile()
        assertThrows(CalibrationMappingException::class.java) {
            CalibrationMapper.toKeyLayout(p, p.screenWidthPx, p.screenHeightPx, ScreenOrientation.LANDSCAPE)
        }
    }

    @Test fun irregularLayoutFromHeavyNudgeStillMapsOrIsFlaggedByValidator() {
        var p = profile()
        // 把所有键都往第0键方向挤,制造严重不规则/重合布局。
        for (key in 1 until KEY_COUNT) {
            val target = p.basePoints[0]
            val current = p.basePoints[key]
            p = CalibrationMapper.nudgeKey(p, key, target.nx - current.nx, target.ny - current.ny)
        }
        val reason = CalibrationMapper.validateForMapping(p)
        assertNotNull("严重重合的布局必须被校验器拦截", reason)
        assertThrows(CalibrationMappingException::class.java) {
            CalibrationMapper.toKeyLayout(p, p.screenWidthPx, p.screenHeightPx, p.orientation)
        }
    }

    @Test fun landscapeProfileMapsWithSwappedDimensions() {
        val p = profile(width = 2280, height = 1080, orientation = ScreenOrientation.LANDSCAPE)
        val layout = CalibrationMapper.toKeyLayout(p, 2280, 1080, ScreenOrientation.LANDSCAPE)
        assertEquals(2280, layout.widthPx)
        assertEquals(1080, layout.heightPx)
    }

    @Test fun zeroAreaIsRejectedAtConstructionTime() {
        assertThrows(IllegalArgumentException::class.java) {
            ActiveArea(10f, 10f, 10f, 20f) // 宽度为0
        }
        assertThrows(IllegalArgumentException::class.java) {
            NormalizedPoint(Float.NaN, 0f)
        }
    }

    @Test fun validateForMappingRejectsZeroAreaBeforeThrowingDeepInMapper() {
        val p = profile()
        val zeroArea = p.copy(activeArea = ActiveArea(10f, 10f, 10.5f, 10.5f))
        // 宽高为正但极小,仍应可被校验到(不要求必然拒绝,只要不是"悄悄"返回错误结果)。
        val reason = CalibrationMapper.validateForMapping(zeroArea)
        assertNotNull(reason)
    }
}
