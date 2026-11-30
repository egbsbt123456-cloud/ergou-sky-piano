package dev.skypiano.app.touch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlsWindowPolicyTest {
    @Test fun allowsUsableRootWhenWindowListIsUnavailableOrHasInconsistentIds() {
        assertTrue(acceptsControlsActiveRoot(42, emptyList(), emptyList(), true))
        assertTrue(acceptsControlsActiveRoot(42, listOf(ControlsWindow(-1, true)), emptyList(), false))
        assertTrue(acceptsControlsActiveRoot(42, emptyList(), listOf(ControlsWindow(42, true)), false))
    }

    @Test fun rejectsConflictingFocusAndSystemWindows() {
        assertFalse(acceptsControlsActiveRoot(42, listOf(ControlsWindow(7, true)), emptyList(), false))
        assertFalse(acceptsControlsActiveRoot(42, listOf(ControlsWindow(42, false)), emptyList(), false))
        assertFalse(acceptsControlsActiveRoot(42, emptyList(), listOf(ControlsWindow(42, false)), false))
        assertFalse(acceptsControlsActiveRoot(42, listOf(ControlsWindow(-1, true)), listOf(ControlsWindow(7, true)), false))
    }

    @Test fun rejectsUnknownRootIdsNoMatchingWindowAndAmbiguousFocus() {
        assertFalse(acceptsControlsActiveRoot(-1, emptyList(), emptyList(), true))
        assertFalse(acceptsControlsActiveRoot(42, emptyList(), emptyList(), false))
        val candidates = listOf(ControlsWindow(42, true), ControlsWindow(7, true))
        assertFalse(acceptsControlsActiveRoot(42, candidates, emptyList(), false))
        assertFalse(acceptsControlsActiveRoot(42, emptyList(), candidates, false))
    }
}
