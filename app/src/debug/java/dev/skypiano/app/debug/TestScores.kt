package dev.skypiano.app.debug

import dev.skypiano.app.music.*

enum class TestPreset(val label: String) {
    ALL_KEYS("单音15键"), CHORDS("双指三指和弦"), REPEAT_200("重复200ms"),
    REPEAT_100("重复100ms"), REPEAT_50("重复50ms"), MIXED("长短混合"), WIDE_CHORD("15键和弦上限"), CONTROLS("控制测试")
}
object TestScores {
    fun create(preset: TestPreset): MusicScore {
        fun event(time: Long, keys: List<Int>, duration: Long = 60) =
            MusicEvent(time, keys.map { MusicNote(it,time,duration) })
        val events = when (preset) {
            TestPreset.ALL_KEYS -> (0..14).map { event(500+it*200L,listOf(it)) }
            TestPreset.CHORDS -> (0..7).map {
                val keys=listOf(listOf(0,4),listOf(5,7,9),listOf(10,14),listOf(1,6,11))[it%4]
                event(500+it*200L,keys)
            }
            TestPreset.REPEAT_200,TestPreset.REPEAT_100,TestPreset.REPEAT_50 -> {
                val gap=when(preset) { TestPreset.REPEAT_200 -> 200; TestPreset.REPEAT_100 -> 100; else -> 50 }
                (0..19).map { event(500+it*gap.toLong(),listOf(7)) }
            }
            TestPreset.MIXED -> (0..11).map { event(500+it*250L,listOf(it%15),listOf(30L,120L,400L)[it%3]) }
            TestPreset.WIDE_CHORD -> listOf(
                MusicEvent(500, (0..14).map { MusicNote(it, 500, 80, 40 + it * 5) }),
                event(750, listOf(0)), event(950, listOf(14))
            )
            TestPreset.CONTROLS -> (0..39).map { event(500+it*200L,listOf(it%15)) }
        }
        return MusicScore("自生成测试 · ${preset.label}",events,"SkyPiano 测试生成器")
    }
}

