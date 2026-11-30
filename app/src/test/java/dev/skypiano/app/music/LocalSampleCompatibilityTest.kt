package dev.skypiano.app.music

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Read-only opt-in local samples. No third-party music is bundled or copied into this project. */
class LocalSampleCompatibilityTest {
    @Test fun inspectThreeRealSamplesWithoutCopyingResources() {
        val location = System.getProperty("scoreSamplesDir")
        assumeTrue("Provide -PscoreSamplesDir to inspect local real samples", location != null)
        val files = listOf("-青花瓷- 安迪Zoey.txt", "-我怀念的- 安迪Zoey.txt", "-遠い空へ.txt").map { File(location!!, it) }
        assertEquals(3, files.size)
        var passed = 0
        var mixed = 0
        files.forEach { file ->
            try {
                val parsed = SkyStudioParser().parse(file.readBytes(), file.name)
                assertTrue(parsed.score.noteCount > 0)
                assertEquals(parsed.sourceNoteCount, parsed.score.noteCount + parsed.mergedDuplicateCount)
                println("LOCAL_SAMPLE parsed name=${file.name} notes=${parsed.sourceNoteCount} prefix=${parsed.sourceKeyPrefix}")
                passed++
            } catch (error: ScoreParseException) {
                assertEquals(ScoreParseError.MIXED_KEY_PREFIXES, error.error)
                println("LOCAL_SAMPLE rejected-mixed-prefix name=${file.name}")
                mixed++
            }
        }
        assertEquals(1, passed)
        assertEquals(2, mixed)
    }
}


