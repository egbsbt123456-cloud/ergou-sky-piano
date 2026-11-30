package dev.skypiano.app.debug

import dev.skypiano.app.touch.*

/** Revoke synchronously on host lifecycle changes before asynchronously stopping the engine. */
class TestTargetDispatcher(private val backend: TouchDispatcher) : TouchDispatcher {
    private val lock = Any()
    private var permitted = false
    fun arm() = synchronized(lock) { permitted = true }
    fun revoke() = synchronized(lock) { permitted = false }
    override val isAvailable: Boolean get() = synchronized(lock) { permitted && backend.isAvailable }
    override val limits: TouchLimits get() = backend.limits
    override fun dispatch(plan: GesturePlan, onResult: (TouchResult) -> Unit): Boolean =
        synchronized(lock) { if (permitted) backend.dispatch(plan,onResult) else false }
}

