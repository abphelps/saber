package com.example.onyxsdk_pen

import java.util.PriorityQueue
import kotlin.random.Random
import kotlin.system.exitProcess

/*
 * Tests PenController against a simulated Boox, without Android:
 *
 *   kotlinc src/main/kotlin/com/example/onyxsdk_pen/PenController.kt \
 *     src/test/kotlin/com/example/onyxsdk_pen/PenControllerTest.kt \
 *     -include-runtime -d pen.jar && java -jar pen.jar [runs] [seed]
 */

private class Task(val at: Long, val order: Int, val runnable: Runnable)

/** A clock that only moves when it's told to. */
private class FakeClock : PenClock {
    private val tasks = PriorityQueue<Task>(compareBy({ it.at }, { it.order }))
    private var time = 0L
    private var order = 0

    override fun now() = time
    override fun post(task: Runnable, delayMs: Long) {
        tasks += Task(time + delayMs, order++, task)
    }
    override fun cancel(task: Runnable) {
        tasks.removeIf { it.runnable === task }
    }

    fun advance(ms: Long) {
        val end = time + ms
        while (true) {
            val next = tasks.peek()
            if (next == null || next.at > end) break
            tasks.poll()
            time = next.at
            next.runnable.run()
        }
        time = end
    }
}

/** A Boox tablet, a pen, and Flutter, with their delays. */
private class FakeBoox(private val random: Random = Random(0)) : PenHardware {
    val clock = FakeClock()
    val pen = PenController(this, clock, refreshDelayMs = 1000L)
    val events = mutableListOf<String>()

    private var isInkOn = false
    private var isFast = false
    private var isTouching = false
    private var isInkStroke = false
    private var isCanDraw = false

    /** Versions of the page: as Flutter drew it, and as the screen shows it. */
    private var drawn = 0
    private var shown = 0
    /** Page changes and strokes so far. */
    private var latest = 0

    var maxInkLag = 0L
    private var touchedAt = 0L

    private fun log(event: String) { events += "${clock.now()} $event" }
    fun fail(message: String): Nothing =
        throw AssertionError("$message\n" + events.takeLast(40).joinToString("\n"))

    override fun startInk() {
        log("  ink on")
        if (!isInkOn && isTouching && isCanDraw) maxInkLag = maxOf(maxInkLag, clock.now() - touchedAt)
        isInkOn = true
    }
    override fun stopInk() {
        log("  ink off")
        // It can only know about the pen once a message has arrived.
        if (pen.isPenDown && isInkOn && isTouching && pen.isOpen && isCanDraw) fail("Live ink stopped during a stroke")
        if (isInkOn) {
            isInkOn = false
            isInkStroke = false
        }
    }
    override fun showPage() {
        log("  show page")
        if (isInkOn) fail("Showed the page with live ink on")
        // It's on the screen if live ink stays off for long enough.
        val version = drawn
        val offSince = inkOnCount
        clock.post({ if (!isInkOn && offSince == inkOnCount) shown = maxOf(shown, version) }, 290)
    }
    private val inkOnCount get() = events.count { it.endsWith("ink on") }
    override fun setFastScreen(enabled: Boolean) {
        log("  fast $enabled")
        if (enabled == isFast) fail("Fast screen set to $enabled twice")
        isFast = enabled
    }

    /** A source of messages. They can be late, but they stay in order. */
    private inner class Channel(val maxDelayMs: Long) {
        private var lastAt = 0L
        fun send(task: () -> Unit) {
            lastAt = maxOf(lastAt, clock.now() + random.nextLong(0, maxDelayMs + 1))
            clock.post({ task() }, lastAt - clock.now())
        }
    }
    private val sdk = Channel(8)
    private val flutter = Channel(25)

    fun changePage() {
        val version = ++latest
        log("page changes to $version")
        // Flutter tells the platform just before the frame is on its surface.
        clock.post({ pen.onPageChanged() }, 5)
        clock.post({ drawn = maxOf(drawn, version) }, random.nextLong(5, 60))
    }
    fun open() { penUp(); pass(40); log("open"); pen.open(); changePageSilently() }
    /** Redraws the page without telling the platform, as when the app returns. */
    private fun changePageSilently() {
        val version = ++latest
        clock.post({ drawn = maxOf(drawn, version) }, random.nextLong(5, 60))
    }
    fun close() {
        log("close")
        pen.close()
        isInkOn = false
        isInkStroke = false
        isFast = false
    }
    fun setTool(canDraw: Boolean) {
        log("tool draws: $canDraw")
        isCanDraw = canDraw
        pen.onPenChanged(canDraw)
        changePage()
    }
    fun movePages() { log("pages move"); pen.onPagesMoved(); changePage() }
    fun scroll() { log("scroll"); pen.onViewportMoved(); changePage() }
    fun hover() { log("hover"); flutter.send { pen.onPenNear() } }
    fun penDown() {
        if (isTouching) return
        log("pen down")
        isTouching = true
        touchedAt = clock.now()
        if (isInkOn) {
            isInkStroke = true
            sdk.send { pen.onInkDown() }
        }
        flutter.send { pen.onPointerDown() }
    }
    fun penUp() {
        if (!isTouching) return
        log("pen up")
        isTouching = false
        if (isInkStroke) sdk.send { pen.onInkUp() }
        isInkStroke = false
        flutter.send { pen.onPointerUp() }
        val version = ++latest
        clock.post({ drawn = maxOf(drawn, version) }, random.nextLong(5, 60))
    }
    fun pass(ms: Long) {
        clock.advance(ms)
        if (isTouching && pen.isOpen && isCanDraw && !isInkOn && clock.now() - touchedAt > 25) {
            fail("No live ink ${clock.now() - touchedAt} ms into a stroke")
        }
    }

    val isInkReady get() = isInkOn
    val canDrawNow get() = isCanDraw
    val isPenTouching get() = isTouching

    /** Everything must be back to normal once nothing has happened for a while. */
    fun checkSettled() {
        penUp()
        pass(4000)
        if (!pen.isOpen) return
        if (isInkOn != isCanDraw) fail("Live ink is $isInkOn when settled, should be $isCanDraw")
        if (isFast) fail("The screen is still in fast mode")
        // With live ink off, the page reaches the screen by itself.
        if (isCanDraw && shown < latest) fail("The screen shows page version $shown, not $latest")
    }
}

private val tests = mapOf<String, () -> Unit>(
    "ink is ready before the pen lands during a page refresh" to {
        for (gap in 900L..1500L step 10) with(FakeBoox()) {
            setTool(true); open(); pass(2000)
            penDown(); pass(100); penUp()
            pass(gap)
            repeat(12) { hover(); pass(10) }
            if (!isInkReady) fail("No live ink when landing $gap ms after a stroke")
            penDown(); pass(100)
            checkSettled()
        }
    },
    "ink is ready before the pen lands during or after a scroll" to {
        for (gap in 0L..700L step 10) with(FakeBoox()) {
            setTool(true); open(); pass(2000)
            repeat(20) { scroll(); pass(16) }
            pass(gap)
            repeat(12) { hover(); pass(10) }
            if (!isInkReady) fail("No live ink when landing $gap ms after a scroll")
            penDown(); pass(100)
            checkSettled()
        }
    },
    "a long stroke right after another is never interrupted" to {
        for (seed in 0..500) with(FakeBoox(Random(seed))) {
            setTool(true); open(); pass(2000)
            penDown(); pass(40); penUp()
            pass(seed % 12L)
            penDown(); pass(5000)
            checkSettled()
        }
    },
    "the page is shown after coming back to the app" to {
        with(FakeBoox()) {
            setTool(true); open(); pass(2000)
            close(); pass(500); open()
            checkSettled()
        }
    },
    "a page that keeps changing doesn't make strokes lag" to {
        with(FakeBoox()) {
            setTool(true); open(); pass(2000)
            repeat(30) { changePage(); hover(); pass(20) }
            if (!isInkReady) fail("No live ink")
            penDown()
            repeat(30) { changePage(); pass(20) }
            checkSettled()
        }
    },
)

/** Does random things at random times. */
private fun stress(seed: Int) = with(FakeBoox(Random(seed))) {
    val random = Random(seed.toLong() + 1_000_000)
    setTool(true); open()
    repeat(150) {
        when (random.nextInt(20)) {
            in 0..5 -> penDown()
            in 6..10 -> penUp()
            11, 12 -> repeat(random.nextInt(1, 15)) { hover(); pass(random.nextLong(1, 30)) }
            13, 14 -> repeat(random.nextInt(1, 30)) { scroll(); pass(random.nextLong(1, 40)) }
            15 -> changePage()
            16 -> movePages()
            17 -> if (!isPenTouching) setTool(random.nextInt(4) != 0)
            18 -> if (pen.isOpen) { penUp(); pass(40); close() } else open()
            19 -> checkSettled()
        }
        pass(if (random.nextBoolean()) random.nextLong(0, 30) else random.nextLong(0, 1500))
        if (!pen.isOpen && random.nextInt(3) == 0) open()
    }
    checkSettled()
    maxInkLag
}

fun main(args: Array<String>) {
    val runs = args.getOrNull(0)?.toInt() ?: 3000
    val firstSeed = args.getOrNull(1)?.toInt() ?: 0
    var failures = 0
    for ((name, test) in tests) {
        try {
            test()
            println("PASS $name")
        } catch (e: AssertionError) {
            failures++
            println("FAIL $name: ${e.message}")
        }
    }
    var failedRuns = 0
    var maxLag = 0L
    for (seed in firstSeed until firstSeed + runs) {
        try {
            maxLag = maxOf(maxLag, stress(seed))
        } catch (e: AssertionError) {
            if (failedRuns++ < 2) println("FAIL random run $seed: ${e.message}")
        }
    }
    println("Random runs: ${runs - failedRuns} of $runs passed. Longest wait for live ink: $maxLag ms")
    if (failures + failedRuns > 0) exitProcess(1)
}
