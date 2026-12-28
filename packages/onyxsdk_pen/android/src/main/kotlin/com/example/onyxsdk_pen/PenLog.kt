package com.example.onyxsdk_pen

/**
 * Remembers what the pen and screen did recently, for problem reports.
 *
 * It only has times and pen events, not what was written.
 */
internal object PenLog {
    private const val MAX_EVENTS = 4000
    private val events = ArrayDeque<String>()

    private var strokes = 0
    private var lateStrokes = 0
    private var longestWaitMs = 0L

    @Synchronized
    fun add(timeMs: Long, event: String) {
        if (events.size >= MAX_EVENTS) events.removeFirst()
        events.addLast("$timeMs $event")
    }

    /** A stroke that waited [waitMs] for live ink, or 0 if it was ready. */
    @Synchronized
    fun addStroke(waitMs: Long) {
        strokes++
        if (waitMs <= 0) return
        lateStrokes++
        longestWaitMs = maxOf(longestWaitMs, waitMs)
    }

    @Synchronized
    fun report(nowMs: Long): String = buildString {
        appendLine("Strokes since the app started: $strokes")
        appendLine("Started without live ink: $lateStrokes, longest wait $longestWaitMs ms")
        appendLine("Reported at $nowMs. Times are in milliseconds.")
        for (event in events) appendLine(event)
    }
}
