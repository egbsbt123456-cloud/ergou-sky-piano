package dev.skypiano.app.touch

import org.junit.Assert.*
import org.junit.Test

class SerializedTouchDispatcherTest {
    private class Backend : TouchDispatcher {
        override var isAvailable = true
        override val limits = TouchLimits(10,1000)
        var callback: ((TouchResult)->Unit)? = null
        var rejected = false
        var throwing = false
        var calls = 0
        override fun dispatch(plan: GesturePlan, onResult: (TouchResult)->Unit): Boolean {
            calls++
            if (throwing) throw IllegalStateException("uncertain platform outcome")
            if (rejected) return false
            callback = onResult
            return true
        }
    }
    private fun plan() = GesturePlan(listOf(TouchStroke(0,TouchPoint(50f,50f),60)),500,300)

    @Test fun rejectsSecondRequestUntilTerminalResult() {
        val backend = Backend()
        val gate = SerializedTouchDispatcher(backend)
        assertTrue(gate.dispatch(plan()) {})
        assertFalse(gate.dispatch(plan()) {})
        backend.callback!!(TouchResult.COMPLETED)
        assertFalse(gate.isBusy)
        assertTrue(gate.dispatch(plan()) {})
        assertEquals(2, backend.calls)
    }
    @Test fun staleCallbackCannotReleaseNewRequest() {
        val backend = Backend()
        val gate = SerializedTouchDispatcher(backend)
        var notifications = 0
        gate.dispatch(plan()) { notifications++ }
        val old = backend.callback!!
        old(TouchResult.COMPLETED)
        gate.dispatch(plan()) { notifications++ }
        old(TouchResult.CANCELLED)
        assertTrue(gate.isBusy)
        assertEquals(1, notifications)
    }
    @Test fun serviceLossKeepsLeaseUntilLateTerminalCallback() {
        val backend = Backend()
        val gate = SerializedTouchDispatcher(backend)
        gate.dispatch(plan()) {}
        backend.callback!!(TouchResult.SERVICE_LOST)
        assertTrue(gate.isBusy)
        assertFalse(gate.dispatch(plan()) {})
        backend.callback!!(TouchResult.CANCELLED)
        assertTrue(gate.dispatch(plan()) {})
    }
    @Test fun explicitRejectionReleasesButUncertainExceptionDoesNot() {
        val backend = Backend()
        val gate = SerializedTouchDispatcher(backend)
        backend.rejected = true
        assertFalse(gate.dispatch(plan()) {})
        assertFalse(gate.isBusy)
        backend.rejected = false
        backend.throwing = true
        var result: TouchResult? = null
        assertTrue(gate.dispatch(plan()) { result=it })
        assertEquals(TouchResult.SERVICE_LOST, result)
        assertTrue(gate.isBusy)
    }
    @Test fun unavailableAndSystemLimitsDoNotReachBackend() {
        val backend = Backend()
        val gate = SerializedTouchDispatcher(backend)
        backend.isAvailable=false
        assertFalse(gate.dispatch(plan()) {})
        backend.isAvailable=true
        assertFalse(gate.dispatch(GesturePlan((0..10).map { TouchStroke(it,TouchPoint(it.toFloat(),1f),60) },500,300)) {})
        assertFalse(gate.dispatch(GesturePlan(listOf(TouchStroke(0,TouchPoint(1f,1f),1001)),500,300)) {})
        assertEquals(0, backend.calls)
    }
}

