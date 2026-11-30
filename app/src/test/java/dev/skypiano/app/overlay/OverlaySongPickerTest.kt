package dev.skypiano.app.overlay

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OverlaySongPickerTest {
    private val songs = listOf(OverlaySongChoice(null, "内置", true), OverlaySongChoice("a", "晨曲", false))

    @Test fun choosesOnlyVisibleIdFromTheOriginalGameAndClosesAfterSaving() = runTest {
        var focused = "game"
        val saved = mutableListOf<String?>()
        val finish = CompletableDeferred<Unit>()
        val picker = OverlaySongPicker(backgroundScope, { focused }, { songs }, { id ->
            saved += id
            finish.await()
        }, {}, { fail(it) })
        picker.open("game")
        runCurrent()
        assertEquals(songs, picker.choices)
        picker.choose("missing")
        focused = "another-window"
        picker.choose("a")
        runCurrent()
        assertTrue(saved.isEmpty())

        focused = "game"
        picker.choose("a")
        picker.choose(null)
        runCurrent()
        assertEquals(listOf("a"), saved)
        assertTrue(picker.isChoosing)
        finish.complete(Unit)
        runCurrent()
        assertFalse(picker.isOpen)
        assertFalse(picker.isChoosing)
    }

    @Test fun keyboardFocusTransitionKeepsPickerButLeavingGameClosesIt() = runTest {
        var focused: String? = "game"
        val messages = mutableListOf<String>()
        val picker = OverlaySongPicker(backgroundScope, { focused }, { songs }, {}, {}, { messages += it })
        picker.open("game")
        runCurrent()

        focused = null
        picker.windowChanged(null)
        advanceTimeBy(60)
        focused = "game"
        picker.windowChanged(null) // The overlay owns keyboard focus and still sees the underlying game.
        advanceTimeBy(120)
        runCurrent()
        assertTrue(picker.isOpen)

        focused = "another-window"
        picker.windowChanged(focused)
        advanceTimeBy(120)
        runCurrent()
        assertFalse(picker.isOpen)
        assertEquals(1, messages.size)
    }

    @Test fun temporaryMissingFocusAtLoadDoesNotClosePickerOrPermitChoosing() = runTest {
        var focused: String? = null
        val saved = mutableListOf<String?>()
        val picker = OverlaySongPicker(backgroundScope, { focused }, { songs }, { saved += it }, {}, { fail(it) })
        picker.open("game")
        runCurrent()
        assertEquals(songs, picker.choices)
        picker.choose("a")
        runCurrent()
        assertTrue(saved.isEmpty())
        advanceTimeBy(60)
        focused = "game"
        advanceTimeBy(60)
        runCurrent()
        assertTrue(picker.isOpen)
        picker.choose("a")
        runCurrent()
        assertEquals(listOf<String?>("a"), saved)
        assertFalse(picker.isOpen)
    }

    @Test fun dismissAndReopenRejectsAnOldLoadThatReturnsAfterCancellation() = runTest {
        val stale = CompletableDeferred<List<OverlaySongChoice>>()
        var loads = 0
        val picker = OverlaySongPicker(backgroundScope, { "game" }, {
            if (loads++ == 0) withContext(NonCancellable) { stale.await() } else songs
        }, {}, {}, { fail(it) })
        picker.open("game")
        runCurrent()
        picker.dismiss()
        picker.open("game")
        runCurrent()
        stale.complete(listOf(OverlaySongChoice("old", "过期结果", false)))
        runCurrent()
        assertEquals(songs, picker.choices)
    }

    @Test fun cancellingSaveCancelsOnlyPickerWorkAndSaveFailureCanRetry() = runTest {
        var attempts = 0
        val errors = mutableListOf<String>()
        val waitForSave = CompletableDeferred<Unit>()
        var cancelled = false
        val picker = OverlaySongPicker(backgroundScope, { "game" }, { songs }, {
            if (attempts++ == 0) throw IOException("save failed")
            try {
                waitForSave.await()
            } finally {
                cancelled = !waitForSave.isCompleted
            }
        }, {}, { errors += it })
        picker.open("game")
        runCurrent()
        picker.choose("a")
        runCurrent()
        assertEquals(1, errors.size)
        assertTrue(picker.isOpen)
        assertFalse(picker.isChoosing)

        picker.choose(null)
        runCurrent()
        assertTrue(picker.isChoosing)
        picker.dismiss()
        runCurrent()
        assertTrue(cancelled)
        assertFalse(picker.isOpen)
    }
}
