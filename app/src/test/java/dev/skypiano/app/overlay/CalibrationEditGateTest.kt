package dev.skypiano.app.overlay

import org.junit.Assert.*
import org.junit.Test

class CalibrationEditGateTest {
    @Test fun playbackBlockedFromRequestUntilWindowRemoved() {
        val gate=CalibrationEditGate()
        assertFalse(gate.blocksPlayback)
        assertTrue(gate.begin());assertTrue(gate.blocksPlayback)
        gate.opened();assertTrue(gate.blocksPlayback)
        assertTrue(gate.saving());assertTrue(gate.blocksPlayback)
        gate.close();assertFalse(gate.blocksPlayback)
    }
    @Test fun duplicateOpenAndSaveAreRejected() {
        val gate=CalibrationEditGate()
        gate.begin();assertFalse(gate.begin());assertFalse(gate.saving())
        gate.opened();assertTrue(gate.saving());assertFalse(gate.saving())
    }
    @Test fun failedSaveKeepsPlaybackBlockedAndAllowsRetry() {
        val gate=CalibrationEditGate()
        gate.begin();gate.opened();gate.saving();gate.saveFailed()
        assertTrue(gate.blocksPlayback);assertTrue(gate.saving())
    }
    @Test fun failedOpenAndLifecycleCancelAllowNewSession() {
        val gate=CalibrationEditGate()
        gate.begin();gate.close();assertFalse(gate.blocksPlayback)
        assertTrue(gate.begin());gate.opened();gate.close();assertTrue(gate.begin())
    }
}
