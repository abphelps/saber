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
        val isGray = dest[1] < 0.05
        if (isGray) {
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
        } else if (isGray) {
            // Light grays may be drawn as white, which can't be seen,
            // so draw them as a mid gray until the page is shown.
            if (dest[2] < 0.95) dest[2] = minOf(dest[2], 0.5f)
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

    private val clock = object : PenClock {
        /** All SDK calls, including the delayed ones, run on the main thread. */
        private val handler = Handler(Looper.getMainLooper())
        override fun now() = SystemClock.uptimeMillis()
        override fun post(task: Runnable, delayMs: Long) {
            handler.postDelayed(task, delayMs)
        }
        override fun cancel(task: Runnable) = handler.removeCallbacks(task)
        fun onMainThread(task: () -> Unit) {
            handler.post(task)
        }
    }

    private var isInkOn = false
    /** When live ink was last turned on. */
    private var inkOnAt = 0L

    private val hardware = object : PenHardware {
        /**
         * Enabling raw drawing resets the SDK's pen settings,
         * so they are set again after every enable.
         */
        override fun startInk() {
            if (strokeStyle == StrokeStyle.Pencil) disablePencilTilt() else restorePencilTilt()
            if (areRegionsOutdated) {
                touchHelper.setRawDrawingEnabled(false)
                updateLimitRect()
            }
            touchHelper.setRawDrawingEnabled(true)
            touchHelper.setStrokeStyle(strokeStyleToOnyx(strokeStyle))
            touchHelper.setStrokeWidth(strokeWidth)
            touchHelper.setStrokeColor(strokeColor)
            if (!isInkOn) {
                isInkOn = true
                inkOnAt = clock.now()
                log("ink on")
            }
        }

        override fun stopInk() {
            if (strokeStyle != StrokeStyle.Pencil) restorePencilTilt()
            touchHelper.setRawDrawingEnabled(false)
            if (isInkOn) log("ink off")
            isInkOn = false
        }

        /**
         * GU only changes the pixels that differ. GC would drive the whole
         * page to black and back, which is seen as a dark flash.
         */
        override fun showPage() {
            EpdController.invalidate(view, UpdateMode.GU)
            log("show page")
        }

        override fun setFastScreen(enabled: Boolean) {
            if (enabled) {
                EpdController.applyTransientUpdate(UpdateMode.ANIMATION_X)
            } else {
                EpdController.clearTransientUpdate(true)
            }
            log("fast screen $enabled")
        }
    }

    private val pen = PenController(
        hardware,
        clock,
        refreshDelayMs = (creationParams?.get("refreshDelayMs") as? Number)?.toLong() ?: 1000L
    )

    private fun log(event: String) = PenLog.add(clock.now(), event)

    /** Whether the tool uses live ink, and there is a page in sight. */
    private fun canDraw() = strokeStyle != StrokeStyle.Disabled && regions?.isEmpty() != true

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

    private val callback: RawInputCallback = object: RawInputCallback() {
        override fun onBeginRawDrawing(b: Boolean, touchPoint: TouchPoint) {
            clock.onMainThread { onInkDown("ink stroke begins") }
        }

        override fun onEndRawDrawing(b: Boolean, touchPoint: TouchPoint) {
            clock.onMainThread { onInkUp("ink stroke ends") }
        }

        override fun onPenActive(touchPoint: TouchPoint) {
            clock.onMainThread { onPenNear("SDK") }
        }

        override fun onRawDrawingTouchPointMoveReceived(touchPoint: TouchPoint) {}

        override fun onRawDrawingTouchPointListReceived(touchPointList: TouchPointList) {}

        override fun onBeginRawErasing(b: Boolean, touchPoint: TouchPoint) {
            clock.onMainThread { onInkDown("eraser begins") }
        }

        override fun onEndRawErasing(b: Boolean, touchPoint: TouchPoint) {
            clock.onMainThread { onInkUp("eraser ends") }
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
        if (enabled == pen.isOpen) return
        log(if (enabled) "open" else "close")
        if (enabled) {
            touchHelper.openRawDrawing()
            areRegionsOutdated = true
            pen.open()
        } else {
            pen.close()
            restorePencilTilt()
            touchHelper.closeRawDrawing()
            isInkOn = false
        }
    }

    private fun onInkDown(event: String) {
        log(event)
        pen.onInkDown()
    }

    private fun onInkUp(event: String) {
        log(event)
        pen.onInkUp()
    }

    private fun onPenNear(source: String) {
        log("pen near ($source)")
        pen.onPenNear()
    }

    /** Flutter says that the pen touched the page at [touchedAt]. */
    private fun onPointerDown(touchedAt: Long) {
        val now = clock.now()
        val wasInkOn = isInkOn
        pen.onPointerDown()
        if (!canDraw()) return
        val waitMs = if (isInkOn) maxOf(0L, inkOnAt - touchedAt) else now - touchedAt
        PenLog.addStroke(waitMs)
        log("pen down ${now - touchedAt} ms ago, ink was ${if (wasInkOn) "on" else "off"}, waited $waitMs ms")
    }

    private fun onPointerUp() {
        log("pen up")
        pen.onPointerUp()
    }

    init {
        channel.setMethodCallHandler(this)
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            areRegionsOutdated = true
            pen.onPenChanged(canDraw())
        }

        @Suppress("UNCHECKED_CAST")
        updateStroke(creationParams as Map<String, Any>?)
        pen.onPenChanged(canDraw())
        setDraw(true)
    }

    override fun onMethodCall(@NonNull call: MethodCall, @NonNull result: Result) {
        if (call.method == "updateStroke") {
            val params = call.arguments<Map<String, Any>?>()
            val oldPen = Triple(strokeStyle, strokeWidth, strokeColor)
            val couldDraw = canDraw()
            updateStroke(params)
            val havePagesMoved = updateRegions(params)
            if (oldPen != Triple(strokeStyle, strokeWidth, strokeColor) || couldDraw != canDraw()) {
                log("pen is $strokeStyle, width $strokeWidth, can draw ${canDraw()}")
                pen.onPenChanged(canDraw())
            }
            if (havePagesMoved) {
                log("pages are at ${regions?.joinToString { it.toShortString() }}")
                pen.onPagesMoved()
            }
            pen.onPageChanged()
            result.success(null)
        } else if (call.method == "pageChanged") {
            pen.onPageChanged()
            result.success(null)
        } else if (call.method == "viewportMoved") {
            if (!pen.isMoving) log("scroll or zoom")
            pen.onViewportMoved()
            result.success(null)
        } else if (call.method == "penNear") {
            onPenNear("Flutter")
            result.success(null)
        } else if (call.method == "penDown") {
            onPointerDown(call.arguments<Number>()?.toLong() ?: clock.now())
            result.success(null)
        } else if (call.method == "penUp") {
            onPointerUp()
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
