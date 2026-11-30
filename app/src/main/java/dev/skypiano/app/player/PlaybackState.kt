package dev.skypiano.app.player

enum class PlaybackState { IDLE, PREPARING, PLAYING, PAUSING, PAUSED, STOPPING, COMPLETED, ERROR }
enum class PlaybackError { INVALID_REQUEST, UNAVAILABLE, DISPATCH_REJECTED, GESTURE_CANCELLED, CALLBACK_TIMEOUT, SAFETY_STOP }

data class PlaybackFailure(val kind: PlaybackError, val message: String)
data class PlaybackSnapshot(
    val state: PlaybackState = PlaybackState.IDLE,
    val sessionId: Long = 0,
    val positionMs: Long = 0,
    val totalMs: Long = 0,
    val speed: Double = 1.0,
    val dispatchedEvents: Int = 0,
    val skippedEvents: Int = 0,
    val inFlight: Boolean = false,
    val failure: PlaybackFailure? = null,
    val trimmedNotes: Int = 0
)
enum class TraceKind { DISPATCHED, COMPLETED, CANCELLED, SKIPPED, REJECTED, SERVICE_LOST, CALLBACK_TIMEOUT }
data class PlaybackTrace(
    val sessionId: Long, val eventIndex: Int, val songTimeMs: Long, val kind: TraceKind,
    val targetNanos: Long, val actualNanos: Long, val touchDurationMs: Long = 0,
    /** Actual dispatched keys when platform limits required pruning this chord. */
    val playedKeys: List<Int>? = null
)
data class PlaybackPolicy(
    val maxLatenessMs: Long = 30,
    val callbackGraceMs: Long = 1000,
    val tickMs: Long = 10,
    val maxTouchDurationMs: Long = 200
) {
    init {
        require(maxLatenessMs in 0..10_000 && callbackGraceMs in 1..60_000)
        require(tickMs in 1..50 && maxTouchDurationMs in 1..1000)
    }
}

