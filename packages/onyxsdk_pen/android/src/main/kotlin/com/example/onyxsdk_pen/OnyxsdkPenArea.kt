package com.example.onyxsdk_pen

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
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

internal class OnyxsdkPenArea(context: Context, messenger: BinaryMessenger, id: Int, creationParams: Map<String?, Any?>?) : PlatformView, MethodCallHandler {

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
        if (!isOpen) return
        val enabled = strokeStyle != StrokeStyle.Disabled
        if (strokeStyle == StrokeStyle.Pencil) disablePencilTilt() else restorePencilTilt()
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

    private fun updateLimitRect() {
        val limit = Rect()
        view.getLocalVisibleRect(limit)
        touchHelper.setLimitRect(limit, emptyList<Rect>())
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

    private val refresh = Runnable { forceRefresh() }

    private val callback: RawInputCallback = object: RawInputCallback() {
        private fun cancelRefresh() {
            handler.removeCallbacks(refresh)
        }

        private fun scheduleRefresh() {
            cancelRefresh()
            handler.postDelayed(refresh, refreshDelayMs)
        }

        override fun onBeginRawDrawing(b: Boolean, touchPoint: TouchPoint) {
            cancelRefresh()
        }

        override fun onEndRawDrawing(b: Boolean, touchPoint: TouchPoint) {
            scheduleRefresh()
        }

        override fun onRawDrawingTouchPointMoveReceived(touchPoint: TouchPoint) {}

        override fun onRawDrawingTouchPointListReceived(touchPointList: TouchPointList) {}

        override fun onBeginRawErasing(b: Boolean, touchPoint: TouchPoint) {
            cancelRefresh()
        }

        override fun onEndRawErasing(b: Boolean, touchPoint: TouchPoint) {
            scheduleRefresh()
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
            updateLimitRect()
            applyPen()
        } else {
            handler.removeCallbacks(refresh)
            isOpen = false
            restorePencilTilt()
            touchHelper.closeRawDrawing()
        }
    }

    private fun forceRefresh() {
        if (!isOpen) return
        touchHelper.setRawDrawingEnabled(false)
        EpdController.invalidate(view, UpdateMode.GC)
        applyPen()
    }

    init {
        channel.setMethodCallHandler(this)
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isOpen) {
                touchHelper.setRawDrawingEnabled(false)
                updateLimitRect()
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
            updateStroke(params)
            applyPen()
            // Show whatever changed on the page while the pen held the screen.
            EpdController.invalidate(view, UpdateMode.GC)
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
