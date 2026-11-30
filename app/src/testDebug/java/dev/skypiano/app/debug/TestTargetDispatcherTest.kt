package dev.skypiano.app.debug

import dev.skypiano.app.touch.*
import org.junit.Assert.*
import org.junit.Test

class TestTargetDispatcherTest {
    private class Backend : TouchDispatcher {
        override var isAvailable=true
        override val limits=TouchLimits(10,1000)
        var calls=0
        var result:((TouchResult)->Unit)?=null
        override fun dispatch(plan:GesturePlan,onResult:(TouchResult)->Unit):Boolean { calls++;result=onResult;return true }
    }
    private val plan=GesturePlan(listOf(TouchStroke(0,TouchPoint(5f,5f),40)),100,100)
    @Test fun onlyExplicitlyArmedPageCanInject() {
        val backend=Backend()
        val target=TestTargetDispatcher(backend)
        assertFalse(target.isAvailable)
        assertFalse(target.dispatch(plan){})
        target.arm()
        assertTrue(target.dispatch(plan){})
        target.revoke()
        assertFalse(target.isAvailable)
        assertFalse(target.dispatch(plan){})
        assertEquals(1,backend.calls)
    }
    @Test fun terminalCallbackDoesNotRearmRevokedPage() {
        val backend=Backend()
        val target=TestTargetDispatcher(SerializedTouchDispatcher(backend))
        target.arm()
        target.dispatch(plan){}
        target.revoke()
        backend.result!!(TouchResult.COMPLETED)
        assertFalse(target.dispatch(plan){})
        assertEquals(1,backend.calls)
    }
    @Test fun permissionUnavailableCannotBeOverriddenByArming() {
        val backend=Backend()
        backend.isAvailable=false
        val target=TestTargetDispatcher(backend)
        target.arm()
        assertFalse(target.isAvailable)
    }
}

