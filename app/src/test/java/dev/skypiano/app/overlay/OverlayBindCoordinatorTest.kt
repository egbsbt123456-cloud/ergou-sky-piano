package dev.skypiano.app.overlay

import org.junit.Assert.*
import org.junit.Test

class OverlayBindCoordinatorTest {
    @Test fun firstPressTriggersBindAndMarksPendingShow() {
        val c = OverlayBindCoordinator()
        assertTrue(c.onTogglePressed())
        assertEquals(OverlayBindState.BINDING, c.state)
        assertTrue(c.pendingShowAfterBind)
    }

    @Test fun secondPressWhileBindingDoesNotRebind() {
        val c = OverlayBindCoordinator()
        c.onTogglePressed()
        assertFalse(c.onTogglePressed())
        assertEquals(OverlayBindState.BINDING, c.state)
    }

    @Test fun pressWhileAlreadyBoundDoesNotRebind() {
        val c = OverlayBindCoordinator()
        c.onTogglePressed()
        c.onServiceConnected(hostActive = true)
        assertFalse(c.onTogglePressed())
        assertEquals(OverlayBindState.BOUND, c.state)
    }

    @Test fun connectionAfterPressWhileHostActiveShouldShow() {
        val c = OverlayBindCoordinator()
        c.onTogglePressed()
        assertTrue(c.onServiceConnected(hostActive = true))
        assertEquals(OverlayBindState.BOUND, c.state)
        assertFalse(c.pendingShowAfterBind)
    }

    @Test fun lateConnectionAfterHostLeftShouldNotShow() {
        val c = OverlayBindCoordinator()
        c.onTogglePressed()
        // 用户在绑定尚未完成时就离开了页面(onPause),迟到的onServiceConnected不应再触发显示。
        assertFalse(c.onServiceConnected(hostActive = false))
        assertEquals(OverlayBindState.BOUND, c.state)
    }

    @Test fun bindRequestFailureResetsToUnbound() {
        val c = OverlayBindCoordinator()
        c.onTogglePressed()
        c.onBindRequestFailed()
        assertEquals(OverlayBindState.UNBOUND, c.state)
        assertFalse(c.pendingShowAfterBind)
    }

    @Test fun disconnectReturnsToUnbound() {
        val c = OverlayBindCoordinator()
        c.onTogglePressed()
        c.onServiceConnected(hostActive = true)
        c.onServiceDisconnected()
        assertEquals(OverlayBindState.UNBOUND, c.state)
    }

    @Test fun unbindRequestedResetsPendingFlagToo() {
        val c = OverlayBindCoordinator()
        c.onTogglePressed()
        c.onUnbindRequested()
        assertEquals(OverlayBindState.UNBOUND, c.state)
        assertFalse(c.pendingShowAfterBind)
    }

    @Test fun afterFullCycleCanBindAgain() {
        val c = OverlayBindCoordinator()
        c.onTogglePressed()
        c.onServiceConnected(hostActive = true)
        c.onUnbindRequested()
        assertTrue(c.onTogglePressed())
        assertEquals(OverlayBindState.BINDING, c.state)
    }
}
