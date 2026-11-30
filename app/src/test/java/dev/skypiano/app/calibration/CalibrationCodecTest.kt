package dev.skypiano.app.calibration

import org.junit.Assert.*
import org.junit.Test

class CalibrationCodecTest {
    private fun profile(id: String = "a", name: String = "手机默认") = CalibrationMapper.createDefaultProfile(
        id = id, name = name, screenWidthPx = 1080, screenHeightPx = 2280,
        densityDpi = 440, orientation = ScreenOrientation.PORTRAIT, nowMs = 42L
    )

    @Test fun emptyListRoundTrips() {
        val encoded = CalibrationCodec.encode(emptyList())
        val decoded = CalibrationCodec.decode(encoded)
        assertEquals(emptyList<CalibrationProfile>(), decoded.profiles)
        assertNull(decoded.fatalError)
    }

    @Test fun multipleProfilesRoundTripWithStableIds() {
        val profiles = listOf(profile("a", "手机"), profile("b", "平板").copy(screenWidthPx = 1600, screenHeightPx = 2560))
        val encoded = CalibrationCodec.encode(profiles)
        val decoded = CalibrationCodec.decode(encoded)
        assertEquals(2, decoded.profiles.size)
        assertEquals(setOf("a", "b"), decoded.profiles.map { it.id }.toSet())
        assertEquals(0, decoded.skippedCorrupted)
        assertEquals(0, decoded.skippedFutureSchema)
    }

    @Test fun blankInputDecodesToEmptyWithoutError() {
        val decoded = CalibrationCodec.decode("")
        assertEquals(emptyList<CalibrationProfile>(), decoded.profiles)
        assertNull(decoded.fatalError)
    }

    @Test fun corruptedTopLevelJsonReportsFatalErrorAndKeepsListEmpty() {
        val decoded = CalibrationCodec.decode("{not valid json array")
        assertTrue(decoded.profiles.isEmpty())
        assertNotNull(decoded.fatalError)
    }

    @Test fun topLevelNotArrayIsFatalButDoesNotThrow() {
        val decoded = CalibrationCodec.decode("""{"id":"a"}""")
        assertTrue(decoded.profiles.isEmpty())
        assertNotNull(decoded.fatalError)
    }

    @Test fun oneCorruptedEntryIsSkippedWithoutLosingSiblings() {
        val good = CalibrationCodec.encode(listOf(profile("good")))
        val goodElement = good.removeSurrounding("[", "]")
        val mixed = "[$goodElement, {\"id\":\"broken\",\"name\":\"x\"}]"
        val decoded = CalibrationCodec.decode(mixed)
        assertEquals(1, decoded.profiles.size)
        assertEquals("good", decoded.profiles[0].id)
        assertEquals(1, decoded.skippedCorrupted)
        assertNull(decoded.fatalError)
    }

    @Test fun futureSchemaVersionIsSkippedNotCorrupted() {
        val good = CalibrationCodec.encode(listOf(profile("good")))
        val goodElement = good.removeSurrounding("[", "]")
        val future = goodElement.replace("\"schemaVersion\":1", "\"schemaVersion\":999")
            .replace("\"id\":\"good\"", "\"id\":\"future\"")
        val mixed = "[$goodElement, $future]"
        val decoded = CalibrationCodec.decode(mixed)
        assertEquals(1, decoded.profiles.size)
        assertEquals("good", decoded.profiles[0].id)
        assertEquals(1, decoded.skippedFutureSchema)
        assertEquals(0, decoded.skippedCorrupted)
    }

    @Test fun constructionTimeInvariantViolationIsTreatedAsCorrupted() {
        // 直接拼一个 screenWidthPx 为负数的 JSON,触发 CalibrationProfile 的 init{} 校验失败。
        val good = CalibrationCodec.encode(listOf(profile("good")))
        val goodElement = good.removeSurrounding("[", "]")
        val negative = goodElement.replace("\"screenWidthPx\":1080", "\"screenWidthPx\":-1")
            .replace("\"id\":\"good\"", "\"id\":\"negative\"")
        val decoded = CalibrationCodec.decode("[$negative]")
        assertEquals(0, decoded.profiles.size)
        assertEquals(1, decoded.skippedCorrupted)
    }

    @Test fun futureSchemaElementIsPreservedRawAndSurvivesReEncode() {
        // R1 修复验证(docs/P2_CODEX_REVIEW.md):旧版本 decode 会把未来schema条目直接丢弃,
        // 调用方整体 encode 写回后,这条数据就从原始存储里消失了。现在 decode 额外返回
        // preservedRawElements,encodeWithPreserved 必须把它原样带回去,不能再丢失。
        val good = CalibrationCodec.encode(listOf(profile("good")))
        val goodElement = good.removeSurrounding("[", "]")
        val future = goodElement.replace("\"schemaVersion\":1", "\"schemaVersion\":999")
            .replace("\"id\":\"good\"", "\"id\":\"future\"")
        val mixed = "[$goodElement, $future]"
        val decoded = CalibrationCodec.decode(mixed)
        assertEquals(1, decoded.preservedRawElements.size)

        // 模拟"保存另一套正常配置"的写路径:只重写已解析的 profiles,但必须带上 preservedRawElements。
        val rewritten = CalibrationCodec.encodeWithPreserved(decoded.profiles, decoded.preservedRawElements)
        val redecoded = CalibrationCodec.decode(rewritten)
        assertEquals(1, redecoded.profiles.size)
        assertEquals(1, redecoded.skippedFutureSchema)
        assertEquals("good", redecoded.profiles[0].id)
    }

    @Test fun corruptedElementIsPreservedRawAndNotPermanentlyDeleted() {
        val good = CalibrationCodec.encode(listOf(profile("good")))
        val goodElement = good.removeSurrounding("[", "]")
        val mixed = "[$goodElement, {\"id\":\"broken\",\"name\":\"x\"}]"
        val decoded = CalibrationCodec.decode(mixed)
        assertEquals(1, decoded.preservedRawElements.size)

        val rewritten = CalibrationCodec.encodeWithPreserved(decoded.profiles, decoded.preservedRawElements)
        val redecoded = CalibrationCodec.decode(rewritten)
        assertEquals(1, redecoded.profiles.size)
        assertEquals(1, redecoded.skippedCorrupted)
    }
}
