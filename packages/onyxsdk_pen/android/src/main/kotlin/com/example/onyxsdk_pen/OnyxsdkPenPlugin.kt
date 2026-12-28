package com.example.onyxsdk_pen

import android.app.Activity
import android.os.Handler
import android.os.Looper
import androidx.annotation.NonNull
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import com.onyx.android.sdk.rx.RxManager

import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.MethodChannel.MethodCallHandler
import io.flutter.plugin.common.MethodChannel.Result
import org.lsposed.hiddenapibypass.HiddenApiBypass

/** OnyxsdkPenPlugin */
class OnyxsdkPenPlugin: FlutterPlugin, MethodCallHandler, ActivityAware {
  /// The MethodChannel that will the communication between Flutter and native Android
  ///
  /// This local reference serves to register the plugin with the Flutter Engine and unregister it
  /// when the Flutter Engine is detached from the Activity
    private lateinit var channel : MethodChannel

  /// Used to find where the app's window is on the screen
  private var activity: Activity? = null

  override fun onAttachedToActivity(binding: ActivityPluginBinding) {
    activity = binding.activity
  }

  override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
    activity = binding.activity
  }

  override fun onDetachedFromActivityForConfigChanges() {
    activity = null
  }

  override fun onDetachedFromActivity() {
    activity = null
  }

  override fun onAttachedToEngine(@NonNull binding: FlutterPlugin.FlutterPluginBinding) {
    channel = MethodChannel(binding.binaryMessenger, "onyxsdk_pen")
    channel.setMethodCallHandler(this)

    // Needed for new Onyx devices
    RxManager.Builder.initAppContext(binding.applicationContext)
    checkHiddenApiBypass()

    binding
      .platformViewRegistry
      .registerViewFactory(
         "onyxsdk_pen_area",
         OnyxsdkPenAreaFactory(binding.binaryMessenger) { activity }
      )
  }

  private fun isOnyxDevice() = android.os.Build.BRAND.lowercase() == "onyx"

  override fun onMethodCall(@NonNull call: MethodCall, @NonNull result: Result) {
    if (call.method == "isOnyxDevice") {
      result.success(isOnyxDevice())
    } else if (call.method == "refreshScreen") {
      // GC drives every pixel to black and back, which clears any ghosting
      if (isOnyxDevice()) {
        val delayMs = call.arguments<Number>()?.toLong() ?: 0L
        Handler(Looper.getMainLooper()).postDelayed({
          EpdController.repaintEveryThing(UpdateMode.GC)
        }, delayMs)
      }
      result.success(null)
    } else if (call.method == "getPenReport") {
      result.success(
        if (!isOnyxDevice()) null else "${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.DISPLAY}\n" +
          PenLog.report(android.os.SystemClock.uptimeMillis())
      )
    } else {
      result.notImplemented()
    }
  }

  override fun onDetachedFromEngine(@NonNull binding: FlutterPlugin.FlutterPluginBinding) {
    channel.setMethodCallHandler(null)
  }

  private fun checkHiddenApiBypass() {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
      HiddenApiBypass.addHiddenApiExemptions("")
    }
  }
}
