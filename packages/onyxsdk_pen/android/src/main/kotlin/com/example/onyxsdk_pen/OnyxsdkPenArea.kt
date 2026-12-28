package com.example.onyxsdk_pen

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.device.Device
import com.onyx.android.sdk.pen.RawInputCallback
import com.onyx.android.sdk.pen.TouchHelper
import com.onyx.android.sdk.pen.data.TouchPointList
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.MethodChannel.MethodCallHandler
import io.flutter.plugin.common.MethodChannel.Result
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import androidx.annotation.NonNull

internal class OnyxsdkPenArea(context: Context, messenger: BinaryMessenger, id: Int, creationParams: Map<String?, Any?>?, private val getActivity: () -> Activity?) : PlatformView, MethodCallHandler {

    // This must stay in sync with the OnyxStrokeStyle enum in Dart
    enum class StrokeStyle(val Id: Int) {
        FountainPen(0),
        Pen(1),
        Brush(2),
        Pencil(3),
        Marker(4),
        Disabled(5)
    }

    private val channel: MethodChannel = MethodChannel(messenger, "onyxsdk_pen_area_$id")

    private var strokeWidth = 0.0f
    private var strokeColor = Color.BLACK
    private var strokeStyle = StrokeStyle.FountainPen

    private fun updateStroke(paramsRef: Map<String, Any>?) {
        /*
         Flutter ints are variable width
         Personally, I think it is utterly dumb. I hope there is a way to fix
         int size in flutter (why would you need 64 bits to store srgb??),
         but unless or until there isn't, this stupidity should be performed
         */
        val pureColor = (paramsRef?.get("strokeColor") as? Long)?.toInt()
                              ?: paramsRef?.get("strokeColor") as? Int
                              ?: Color.BLACK
        /*
         ONYXSDK Pen saturates the colors. Whatever it deems as "light" (luma < 128?)
         gets automagically turned to white. Transparency is also accounted apparently.
         Unless this is some case-by-case situation, if resulting color, assuming
         being drawn on absolutely white background, with a fully opaque brush
         is lighter than a certain unknown arbitrary threshold, it turns white,
         otherwise, is saturated to max.
         These thoughts are, however, purely observational. Nothing in documentation
         says this and no binary artifacts have been decompiled to come to these
         conclusions. Thus, feel free to correct my incompetence if I turn out wrong
         */
        var dest = FloatArray(3)
        Color.RGBToHSV(
            Color.red(pureColor),
            Color.green(pureColor),
            Color.blue(pureColor),
            dest
        )
        /*
         Saturation
         I suppose clamping is a sound idea, but the extremes to which the lib
         takes them are unacceptable. Make it white if visually indistinguishable
         from white and colorful otherwise.
        */
        if (dest[1] < 0.05) {
            dest[1] = 0.0f
        } else {
            dest[1] = 1.0f
        }
        /*
         Value
         I want color to show
         So clamp to black if it's visually indistinguishable from black
         and to colorful otherwise. E.g. brown will look red instead of black
        */
        if (dest[2] < 0.2) {
            dest[2] = 0.0f
        } else {
            dest[2] = 1.0f
        }
        strokeColor = Color.HSVToColor(dest)
        strokeWidth = (paramsRef?.get("strokeWidth") as? Double ?: 3.0).toFloat()
        strokeStyle = when (paramsRef?.get("strokeStyle") as? Int ?: 0) {
            0 -> StrokeStyle.FountainPen
            1 -> StrokeStyle.Pen
            2 -> StrokeStyle.Brush
            3 -> StrokeStyle.Pencil
            4 -> StrokeStyle.Marker
            5 -> StrokeStyle.Disabled
            else -> StrokeStyle.Pen
        }
    }

    /**
     * Turns raw drawing on or off to match the current stroke style.
     * Enabling raw drawing resets the SDK's pen settings,
     * so they are set again after every enable.
     */
    private fun applyPen() {
        // The pen comes back on by itself after the page has been shown.
        if (!isOpen || isMoving || isShowingPage) return
        // With no page in sight there is nowhere to draw.
        val enabled = strokeStyle != StrokeStyle.Disabled && regions?.isEmpty() != true
        if (strokeStyle == StrokeStyle.Pencil) disablePencilTilt() else restorePencilTilt()
        if (enabled && areRegionsOutdated) {
            touchHelper.setRawDrawingEnabled(false)
            updateLimitRect()
        }
        touchHelper.setRawDrawingEnabled(enabled)
        if (!enabled) return

        touchHelper.setStrokeStyle(strokeStyleToOnyx(strokeStyle))
        touchHelper.setStrokeWidth(strokeWidth)
        touchHelper.setStrokeColor(strokeColor)
    }

    /** The device's own pencil parameters, while ours are in use. */
    private var savedPencilParameters: FloatArray? = null

    /**
     * Stops the live pencil getting wider as the pen tilts,
     * because Saber doesn't save tilt.
     * These parameters are shared with other apps, so they must be restored.
     */
    private fun disablePencilTilt() {
        if (savedPencilParameters != null) return
        val device = Device.currentDevice()
        // The first parameter is whether tilt is enabled, the second is its scale.
        val parameters = device.getStrokeParameters(TouchHelper.STROKE_STYLE_CHARCOAL)
        if (parameters == null || parameters.size < 2 || parameters[0] == 0f) return
        savedPencilParameters = parameters.copyOf()
        parameters[0] = 0f
        device.setStrokeParameters(TouchHelper.STROKE_STYLE_CHARCOAL, parameters)
    }

    private fun restorePencilTilt() {
        val parameters = savedPencilParameters ?: return
        savedPencilParameters = null
        Device.currentDevice().setStrokeParameters(TouchHelper.STROKE_STYLE_CHARCOAL, parameters)
    }

    /** The visible pages relative to the app's window, or null if not known yet. */
    private var regions: List<Rect>? = null
    /** Whether [regions] has changed since it was given to the SDK. */
    private var areRegionsOutdated = true

    /** Returns whether the regions have changed. */
    private fun updateRegions(params: Map<String, Any>?): Boolean {
        val flat = (params?.get("regions") as? List<*>)?.map { (it as Number).toInt() } ?: return false
        val newRegions = flat.chunked(4)
            .map { (left, top, right, bottom) -> Rect(left, top, right, bottom) }
            .filter { it.width() > 0 && it.height() > 0 }
        if (newRegions == regions) return false
        regions = newRegions
        areRegionsOutdated = true
        return true
    }

    /**
     * Limits the live ink to the visible pages.
     *
     * The SDK wants rects relative to our view. Flutter puts a SurfaceView on
     * a virtual display, where the view thinks it is in the screen's top left
     * corner, so its own bounds would cover the menus above the page.
     */
    private fun updateLimitRect() {
        areRegionsOutdated = false
        val pages = regions
        if (pages == null) {
            val limit = Rect()
            view.getLocalVisibleRect(limit)
            touchHelper.setLimitRect(limit, emptyList<Rect>())
            return
        }
        if (pages.isEmpty()) return

        val window = IntArray(2)
        getActivity()?.window?.decorView?.getLocationOnScreen(window)
        val own = IntArray(2)
        view.getLocationOnScreen(own)
        touchHelper.setLimitRect(
            pages.map { Rect(it).apply { offset(window[0] - own[0], window[1] - own[1]) } },
            emptyList<Rect>()
        )
    }

    private val touchHelper: TouchHelper by lazy { TouchHelper.create(view, callback) }

    private val view: SurfaceView = SurfaceView(context)
    override fun getView(): View {
        return view
    }

    /** All SDK calls, including the delayed refresh, run on the main thread. */
    private val handler = Handler(Looper.getMainLooper())
    private var isOpen = false
    private val refreshDelayMs: Long =
        (creationParams?.get("refreshDelayMs") as? Number)?.toLong() ?: 1000L

    /** Whether the pen is on the screen, drawing live ink. */
    private var isPenDown = false
    /** Whether the page is being scrolled or zoomed. */
    private var isMoving = false
    /** Whether raw drawing is paused so that the page can reach the screen. */
    private var isShowingPage = false
    /** When raw drawing was last paused to show the page. */
    private var pausedAt = 0L
    /** When the pen last touched or hovered over the page. */
    private var penSeenAt = 0L
    private var isRefreshScheduled = false

    private val refresh = Runnable {
        isRefreshScheduled = false
        // Pausing the pen just before it touches would make the stroke lag,
        // so wait for it to leave.
        val isPenNear = SystemClock.uptimeMillis() - penSeenAt < PEN_NEAR_MS
        if (isPenNear && strokeStyle != StrokeStyle.Disabled) {
            scheduleRefresh(PEN_NEAR_MS)
        } else {
            showPage()
        }
    }
    private val resumePen = Runnable {
        isShowingPage = false
        applyPen()
    }
    private val stopMoving = Runnable { endMoving() }

    private fun cancelRefresh() {
        handler.removeCallbacks(refresh)
        isRefreshScheduled = false
    }

    private fun scheduleRefresh(delayMs: Long) {
        cancelRefresh()
        isRefreshScheduled = true
        handler.postDelayed(refresh, delayMs)
    }

    private fun onPenDown() {
        isPenDown = true
        cancelRefresh()
    }

    private fun onPenUp() {
        isPenDown = false
        penSeenAt = SystemClock.uptimeMillis()
        scheduleRefresh(refreshDelayMs)
    }

    private val callback: RawInputCallback = object: RawInputCallback() {
        override fun onBeginRawDrawing(b: Boolean, touchPoint: TouchPoint) {
            handler.post { onPenDown() }
        }

        override fun onEndRawDrawing(b: Boolean, touchPoint: TouchPoint) {
            handler.post { onPenUp() }
        }

        override fun onPenActive(touchPoint: TouchPoint) {
            handler.post { onPenNear() }
        }

        override fun onRawDrawingTouchPointMoveReceived(touchPoint: TouchPoint) {}

        override fun onRawDrawingTouchPointListReceived(touchPointList: TouchPointList) {}

        override fun onBeginRawErasing(b: Boolean, touchPoint: TouchPoint) {
            handler.post { onPenDown() }
        }

        override fun onEndRawErasing(b: Boolean, touchPoint: TouchPoint) {
            handler.post { onPenUp() }
        }

        override fun onRawErasingTouchPointMoveReceived(touchPoint: TouchPoint) {}

        override fun onRawErasingTouchPointListReceived(touchPointList: TouchPointList) {}
    }

    private fun strokeStyleToOnyx(style: StrokeStyle): Int {
        return when (style) {
            StrokeStyle.FountainPen -> TouchHelper.STROKE_STYLE_FOUNTAIN
            StrokeStyle.Pen -> TouchHelper.STROKE_STYLE_PENCIL
            StrokeStyle.Brush -> TouchHelper.STROKE_STYLE_NEO_BRUSH
            StrokeStyle.Pencil -> TouchHelper.STROKE_STYLE_CHARCOAL
            StrokeStyle.Marker -> TouchHelper.STROKE_STYLE_MARKER
            StrokeStyle.Disabled -> TouchHelper.STROKE_STYLE_PENCIL
        }
    }

    private fun setDraw(enabled: Boolean) {
        if (enabled == isOpen) return
        if (enabled) {
            touchHelper.openRawDrawing()
            isOpen = true
            areRegionsOutdated = true
            applyPen()
        } else {
            cancelRefresh()
            handler.removeCallbacks(resumePen)
            handler.removeCallbacks(stopMoving)
            if (isMoving) EpdController.clearTransientUpdate(true)
            isMoving = false
            isShowingPage = false
            isPenDown = false
            isOpen = false
            restorePencilTilt()
            touchHelper.closeRawDrawing()
        }
    }

    /**
     * Shows the page as Flutter drew it, replacing the live ink.
     *
     * Raw drawing holds the screen, so it is paused while the page is shown.
     * GU only changes the pixels that differ. GC would drive the whole page
     * to black and back, which is seen as a dark flash.
     */
    private fun showPage() {
        if (!isOpen || isMoving || isPenDown) return
        touchHelper.setRawDrawingEnabled(false)
        EpdController.invalidate(view, UpdateMode.GU)
        if (strokeStyle == StrokeStyle.Disabled) return
        pausePen(SHOW_PAGE_MS)
    }

    private fun pausePen(durationMs: Long) {
        isShowingPage = true
        pausedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(resumePen)
        handler.postDelayed(resumePen, durationMs)
    }

    /** Uses the screen's fast animation mode until the page stops moving. */
    private fun onViewportMoved() {
        if (!isOpen || isPenDown) return
        if (!isMoving) {
            isMoving = true
            isShowingPage = false
            cancelRefresh()
            handler.removeCallbacks(resumePen)
            touchHelper.setRawDrawingEnabled(false)
            EpdController.applyTransientUpdate(UpdateMode.ANIMATION_X)
        }
        handler.removeCallbacks(stopMoving)
        handler.postDelayed(stopMoving, MOVE_SETTLE_MS)
    }

    private fun endMoving() {
        if (!isMoving) return
        isMoving = false
        EpdController.clearTransientUpdate(true)
        showPage()
    }

    /** Gets the pen ready before it touches, if raw drawing is paused. */
    private fun onPenNear() {
        val now = SystemClock.uptimeMillis()
        penSeenAt = now
        if (!isOpen || isPenDown) return
        if (isMoving) {
            handler.removeCallbacks(stopMoving)
            endMoving()
        } else if (isShowingPage) {
            handler.removeCallbacks(resumePen)
            handler.postDelayed(resumePen, maxOf(0L, pausedAt + MIN_SHOW_PAGE_MS - now))
            // The page may not have reached the screen, so show it again later.
            scheduleRefresh(refreshDelayMs)
        }
    }

    /**
     * Brings raw drawing back at once if it was paused when the pen touched.
     * Live ink matters more than a clean page, which is shown after the stroke.
     */
    private fun onFlutterPenDown() {
        if (!isOpen || strokeStyle == StrokeStyle.Disabled) return
        // The SDK doesn't report a stroke that began while it was paused.
        onPenDown()
        if (!isMoving && !isShowingPage) return
        handler.removeCallbacks(stopMoving)
        handler.removeCallbacks(resumePen)
        if (isMoving) EpdController.clearTransientUpdate(true)
        isMoving = false
        isShowingPage = false
        applyPen()
    }

    private fun onFlutterPenUp() {
        if (isOpen && isPenDown) onPenUp()
    }

    companion object {
        /** How long a page takes to reach the screen with raw drawing off. */
        private const val SHOW_PAGE_MS = 300L
        /** The same, when the pen is about to touch. */
        private const val MIN_SHOW_PAGE_MS = 100L
        /** How long after it was last seen that the pen counts as near. */
        private const val PEN_NEAR_MS = 250L
        /** How long after the last movement the page counts as still. */
        private const val MOVE_SETTLE_MS = 250L
        /** Long enough for Flutter to draw a change before it is shown. */
        private const val REDRAW_MS = 100L
    }

    init {
        channel.setMethodCallHandler(this)
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isOpen) {
                areRegionsOutdated = true
                applyPen()
            }
        }

        @Suppress("UNCHECKED_CAST")
        updateStroke(creationParams as Map<String, Any>?)
        setDraw(true)
    }

    override fun onMethodCall(@NonNull call: MethodCall, @NonNull result: Result) {
        if (call.method == "updateStroke") {
            val params = call.arguments<Map<String, Any>?>()
            val old = Triple(strokeStyle, strokeWidth, strokeColor)
            updateStroke(params)
            if (updateRegions(params) && isOpen && !isPenDown && !isMoving) {
                // Wait for the layout to settle, e.g. while a menu slides open.
                touchHelper.setRawDrawingEnabled(false)
                pausePen(REDRAW_MS)
            }
            if (old != Triple(strokeStyle, strokeWidth, strokeColor)) {
                // Turning the pen off mid-stroke means no pen up is reported.
                if (strokeStyle == StrokeStyle.Disabled) isPenDown = false
                applyPen()
            }
            // Show whatever changed on the page while the pen held the screen.
            // After a stroke, the refresh from lifting the pen does this.
            if (!isPenDown && !isMoving && !isRefreshScheduled) {
                scheduleRefresh(REDRAW_MS)
            }
            result.success(null)
        } else if (call.method == "viewportMoved") {
            onViewportMoved()
            result.success(null)
        } else if (call.method == "penNear") {
            onPenNear()
            result.success(null)
        } else if (call.method == "penDown") {
            onFlutterPenDown()
            result.success(null)
        } else if (call.method == "penUp") {
            onFlutterPenUp()
            result.success(null)
        } else if (call.method == "setDraw") {
            setDraw(call.arguments<Boolean>()!!)
            result.success(null)
        } else {
            result.notImplemented()
        }
    }

    override fun dispose() {
        channel.setMethodCallHandler(null)
        setDraw(false)
    }
}
