package com.example.onyxsdk_pen

/** The parts of the device that [PenController] drives. */
internal interface PenHardware {
    /** Lets the firmware draw live ink, with the current pen and pages. */
    fun startInk()
    /** Stops live ink, so that the page can reach the screen. */
    fun stopInk()
    /** Asks the screen to show the page as Flutter last drew it. */
    fun showPage()
    /** Uses the screen's fast, rough mode, for things that move. */
    fun setFastScreen(enabled: Boolean)
}

/** Time and delayed tasks, which run on the main thread. */
internal interface PenClock {
    fun now(): Long
    fun post(task: Runnable, delayMs: Long)
    fun cancel(task: Runnable)
}

/**
 * Decides when the firmware draws live ink and when the page is shown.
 *
 * Both use the screen, but not at the same time: while live ink is on, the
 * page's own changes don't reach the screen. A stroke that starts while live
 * ink is off is drawn by Flutter, which lags.
 *
 * This doesn't use Android or the Onyx SDK, so it can be tested on its own.
 */
internal class PenController(
    private val hardware: PenHardware,
    private val clock: PenClock,
    private val refreshDelayMs: Long,
) {
    var isOpen = false
        private set
    /** Whether the current tool uses live ink and there is a page to draw on. */
    private var canDraw = false

    /** Whether the SDK says that the pen is on the screen. */
    private var isInkDown = false
    /** Whether Flutter says that the pen is on the screen. */
    private var isPointerDown = false
    val isPenDown get() = isInkDown || isPointerDown

    /** Whether the page is being scrolled or zoomed. */
    var isMoving = false
        private set
    /** Whether live ink is paused so that the page can reach the screen. */
    var isShowingPage = false
        private set
    /** When live ink was last paused to show the page. */
    private var pausedAt = 0L
    /** When the pen last touched or hovered over the page. */
    private var penSeenAt = -PEN_NEAR_MS
    /** When something on the page last changed. */
    private var changedAt = -REDRAW_MS
    private var isRefreshScheduled = false

    private val refresh = Runnable {
        isRefreshScheduled = false
        // Pausing the pen just before it touches would make the stroke lag,
        // so wait for it to leave.
        if (canDraw && clock.now() - penSeenAt < PEN_NEAR_MS) {
            scheduleRefresh(PEN_NEAR_MS)
        } else {
            showPage()
        }
    }
    private val resumeInk = Runnable {
        isShowingPage = false
        applyInk()
    }
    private val stopMoving = Runnable { endMoving() }
    private val endLostStroke = Runnable { onInkUp() }

    fun open() {
        if (isOpen) return
        isOpen = true
        applyInk()
        // The app may have just come back with the page not yet on the screen.
        scheduleRefresh(REDRAW_MS)
    }

    fun close() {
        if (!isOpen) return
        cancelRefresh()
        clock.cancel(resumeInk)
        clock.cancel(stopMoving)
        clock.cancel(endLostStroke)
        if (isMoving) hardware.setFastScreen(false)
        isMoving = false
        isShowingPage = false
        isInkDown = false
        isPointerDown = false
        isOpen = false
    }

    /** The pen, or whether it may draw, has changed. */
    fun onPenChanged(canDraw: Boolean) {
        this.canDraw = canDraw
        applyInk()
    }

    /** The visible pages have changed place. */
    fun onPagesMoved() {
        if (!isOpen || isPenDown || isMoving) return
        // Wait for the layout to settle, e.g. while a menu slides open.
        stopInk()
        pauseInk(REDRAW_MS)
    }

    /** Something on the page may look different. */
    fun onPageChanged() {
        changedAt = clock.now()
        // After a stroke, the refresh from lifting the pen shows this.
        if (!isOpen || isPenDown || isMoving || isRefreshScheduled) return
        scheduleRefresh(REDRAW_MS)
    }

    /** Uses the screen's fast mode until the page stops moving. */
    fun onViewportMoved() {
        if (!isOpen || isPenDown) return
        changedAt = clock.now()
        if (!isMoving) {
            isMoving = true
            isShowingPage = false
            cancelRefresh()
            clock.cancel(resumeInk)
            stopInk()
            hardware.setFastScreen(true)
        }
        clock.cancel(stopMoving)
        clock.post(stopMoving, MOVE_SETTLE_MS)
    }

    /** Gets the pen ready before it touches, if live ink is paused. */
    fun onPenNear() {
        val now = clock.now()
        penSeenAt = now
        if (!isOpen || isPenDown) return
        if (isMoving) {
            clock.cancel(stopMoving)
            endMoving()
        } else if (isShowingPage) {
            clock.cancel(resumeInk)
            clock.post(resumeInk, maxOf(0L, pausedAt + MIN_SHOW_PAGE_MS - now))
            // The page may not have reached the screen, so show it again later.
            scheduleRefresh(refreshDelayMs)
        }
    }

    /** The SDK started a stroke. It doesn't report ones begun while paused. */
    fun onInkDown() {
        if (!isOpen) return
        clock.cancel(endLostStroke)
        isInkDown = true
        cancelRefresh()
    }

    fun onInkUp() {
        clock.cancel(endLostStroke)
        if (!isInkDown) return
        isInkDown = false
        onLifted()
    }

    /**
     * Brings live ink back at once if it was paused when the pen touched.
     * Live ink matters more than a clean page, which is shown after the stroke.
     */
    fun onPointerDown() {
        if (!isOpen || !canDraw) return
        clock.cancel(endLostStroke)
        isPointerDown = true
        cancelRefresh()
        if (!isMoving && !isShowingPage) return
        clock.cancel(stopMoving)
        clock.cancel(resumeInk)
        if (isMoving) hardware.setFastScreen(false)
        isMoving = false
        isShowingPage = false
        applyInk()
    }

    fun onPointerUp() {
        if (!isPointerDown) return
        isPointerDown = false
        // The SDK doesn't report the end of a stroke if live ink was stopped
        // as it began, but this could also be the start of the next stroke.
        if (isInkDown) clock.post(endLostStroke, LOST_STROKE_MS)
        onLifted()
    }

    private fun onLifted() {
        penSeenAt = clock.now()
        if (isOpen && !isPenDown) scheduleRefresh(refreshDelayMs)
    }

    private fun applyInk() {
        // Live ink comes back on by itself after the page has been shown.
        if (!isOpen || isMoving || isShowingPage) return
        if (canDraw) hardware.startInk() else stopInk()
    }

    private fun stopInk() {
        // The SDK won't report the end of this stroke.
        isInkDown = false
        hardware.stopInk()
    }

    private fun showPage() {
        if (!isOpen || isMoving || isPenDown) return
        stopInk()
        hardware.showPage()
        if (canDraw) pauseInk(SHOW_PAGE_MS)
        // Flutter may not have drawn the latest change yet.
        if (clock.now() - changedAt < REDRAW_MS) scheduleRefresh(REDRAW_MS)
    }

    private fun pauseInk(durationMs: Long) {
        isShowingPage = true
        pausedAt = clock.now()
        clock.cancel(resumeInk)
        clock.post(resumeInk, durationMs)
    }

    private fun endMoving() {
        if (!isMoving) return
        isMoving = false
        hardware.setFastScreen(false)
        showPage()
    }

    private fun cancelRefresh() {
        clock.cancel(refresh)
        isRefreshScheduled = false
    }

    private fun scheduleRefresh(delayMs: Long) {
        cancelRefresh()
        isRefreshScheduled = true
        clock.post(refresh, delayMs)
    }

    companion object {
        /** How long a page takes to reach the screen with live ink off. */
        const val SHOW_PAGE_MS = 300L
        /** The same, when the pen is about to touch. */
        const val MIN_SHOW_PAGE_MS = 100L
        /** How long after it was last seen that the pen counts as near. */
        const val PEN_NEAR_MS = 250L
        /** How long after the last movement the page counts as still. */
        const val MOVE_SETTLE_MS = 250L
        /** How much later than Flutter the SDK may report the end of a stroke. */
        const val LOST_STROKE_MS = 200L
        /** Long enough for Flutter to draw a change before it is shown. */
        const val REDRAW_MS = 100L
    }
}
