import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';
import 'package:onyxsdk_pen/onyxsdk_pen.dart';

/// Renders a native Android view which uses the Onyx SDK to draw on the screen.
class OnyxSdkPenArea extends StatefulWidget {
  const new({
    super.key,
    this.refreshDelay = const Duration(seconds: 1),
    this.strokeStyle = OnyxStrokeStyle.fountainPen,
    this.strokeColor = const Color(0xFF000000),
    this.strokeWidth = 3.0,
    this.viewport,
    this.pageChanges,
    this.getDrawableRegions,
    required this.child,
  });

  /// The delay after the pen stroke is finished before the screen is refreshed.
  ///
  /// Setting this too low will cause the screen to refresh while the user
  /// is still writing, which will make the screen get stuck in a half-drawn
  /// state.
  final Duration refreshDelay;
  final OnyxStrokeStyle strokeStyle;
  final Color strokeColor;
  final double strokeWidth;

  /// Notifies when the [child] is scrolled or zoomed.
  ///
  /// The screen uses a fast, rougher refresh until it stops moving.
  final Listenable? viewport;

  /// Notifies when something in the [child] is redrawn without this widget
  /// being rebuilt, e.g. a stroke that fades away.
  final Listenable? pageChanges;

  /// Returns where the live ink may be drawn, in global logical pixels.
  /// This is called after layout.
  ///
  /// If null, the live ink may be drawn anywhere in this widget.
  final List<Rect> Function()? getDrawableRegions;

  final Widget child;

  @override
  State<OnyxSdkPenArea> createState() => _OnyxSdkPenAreaState();

  /// Optional method to initialize the onyxsdk_pen package.
  ///
  /// This method should be called in the main() method before runApp(),
  /// or before the first OnyxSdkPenArea widget is created.
  ///
  /// Returns true if the device is an Onyx device, false otherwise.
  static Future<bool> init() async {
    return await _OnyxSdkPenAreaState._findIsOnyxDevice();
  }
}

class _OnyxSdkPenAreaState extends State<OnyxSdkPenArea>
    with WidgetsBindingObserver {
  static bool? _isOnyxDevice = (kIsWeb || !Platform.isAndroid) ? false : null;
  static Future<bool> _findIsOnyxDevice() async {
    if (_isOnyxDevice != null) return _isOnyxDevice!;

    // use the platform interface to check if the device is an Onyx device
    return _isOnyxDevice = await OnyxsdkPenPlatform.instance.isOnyxDevice();
  }

  bool get isOnyxDevice {
    if (_isOnyxDevice != null) return _isOnyxDevice!;

    _findIsOnyxDevice().then((isOnyxDevice) {
      if (isOnyxDevice != _isOnyxDevice) {
        setState(() {
          _isOnyxDevice = isOnyxDevice;
        });
      }
    });

    // assume it's an Onyx device until the Future completes
    return _isOnyxDevice = true;
  }

  /// The drawable regions as a flat list of left, top, right, bottom
  /// in physical pixels relative to the Flutter view.
  List<int>? _findRegions() {
    final renderBox = context.findRenderObject();
    if (renderBox is! RenderBox || !renderBox.hasSize) return null;

    final bounds = MatrixUtils.transformRect(
      renderBox.getTransformTo(null),
      Offset.zero & renderBox.size,
    );
    final devicePixelRatio = View.of(context).devicePixelRatio;
    return [
      for (final region in widget.getDrawableRegions?.call() ?? [bounds])
        if (region.overlaps(bounds))
          ...() {
            final visible = region.intersect(bounds);
            return [
              (visible.left * devicePixelRatio).ceil(),
              (visible.top * devicePixelRatio).ceil(),
              (visible.right * devicePixelRatio).floor(),
              (visible.bottom * devicePixelRatio).floor(),
            ];
          }(),
    ];
  }

  var _isUpdateScheduled = false;

  /// Sends the pen and its regions to the platform side after layout.
  void _scheduleUpdate() {
    if (_isUpdateScheduled || !isOnyxDevice) return;
    _isUpdateScheduled = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _isUpdateScheduled = false;
      if (!mounted) return;
      _invoke('updateStroke', {...creationParams, 'regions': _findRegions()});
    });
    WidgetsBinding.instance.ensureVisualUpdate();
  }

  /// Parameters to pass to the platform side
  Map<String, dynamic> get creationParams => <String, dynamic>{
    'refreshDelayMs': widget.refreshDelay.inMilliseconds,
    'strokeStyle': widget.strokeStyle.value,
    'strokeColor': widget.strokeColor.toARGB32(),
    'strokeWidth': widget.strokeWidth,
  };

  /// This is used in the platform side to register the view.
  static const viewType = 'onyxsdk_pen_area';

  /// The channel of this widget's own platform view,
  /// or null until the view has been created.
  MethodChannel? _channel;

  void _invoke(String method, Object? arguments) {
    _channel?.invokeMethod(method, arguments).catchError((e) {});
  }

  void _onPlatformViewCreated(int id) {
    _channel = MethodChannel('${viewType}_$id');
    // The widget may have changed while the view was being created.
    _scheduleUpdate();
  }

  void _onViewportMoved() => _invoke('viewportMoved', null);

  /// Whether the stylus is on the screen.
  var _isPenDown = false;

  void _onPageChanged() {
    // This happens for every point of a stroke,
    // which is already shown by the live ink.
    if (!_isPenDown) _invoke('pageChanged', null);
  }

  /// When the platform side was last told that the pen is near.
  var _lastPenNear = Duration.zero;

  /// Tells the platform side about the pen even while raw drawing is paused,
  /// so that it can be brought back early.
  void _onPointer(PointerEvent event) {
    if (event.kind != .stylus) {
      // A tap may have changed something, e.g. selected an image
      if (event is PointerUpEvent) _onPageChanged();
      return;
    }
    switch (event) {
      case PointerHoverEvent():
        // There can be hundreds of these per second
        final elapsed = event.timeStamp - _lastPenNear;
        if (elapsed < const Duration(milliseconds: 30)) return;
        _lastPenNear = event.timeStamp;
        _invoke('penNear', null);
      case PointerDownEvent():
        _isPenDown = true;
        _invoke('penDown', event.timeStamp.inMilliseconds);
      case PointerUpEvent() || PointerCancelEvent():
        _isPenDown = false;
        _invoke('penUp', null);
    }
  }

  @override
  void didUpdateWidget(OnyxSdkPenArea oldWidget) {
    super.didUpdateWidget(oldWidget);

    if (widget.viewport != oldWidget.viewport) {
      oldWidget.viewport?.removeListener(_onViewportMoved);
      widget.viewport?.addListener(_onViewportMoved);
    }

    if (widget.pageChanges != oldWidget.pageChanges) {
      oldWidget.pageChanges?.removeListener(_onPageChanged);
      widget.pageChanges?.addListener(_onPageChanged);
    }

    // Sent on every rebuild: the native side also refreshes the screen,
    // once the pen is up and the page has stopped moving.
    _scheduleUpdate();
  }

  @override
  void initState() {
    WidgetsBinding.instance.addObserver(this);
    widget.viewport?.addListener(_onViewportMoved);
    widget.pageChanges?.addListener(_onPageChanged);
    super.initState();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    widget.viewport?.removeListener(_onViewportMoved);
    widget.pageChanges?.removeListener(_onPageChanged);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    switch (state) {
      case AppLifecycleState.resumed:
        _invoke('setDraw', true);
      case AppLifecycleState.paused:
        _invoke('setDraw', false);
      default:
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!isOnyxDevice) return widget.child;
    return Listener(
      onPointerHover: _onPointer,
      onPointerDown: _onPointer,
      onPointerUp: _onPointer,
      onPointerCancel: _onPointer,
      child: Stack(
        fit: StackFit.expand,
        children: [
          // The Onyx SDK reads the stylus directly, so this view
          // must not take any touches away from Flutter.
          IgnorePointer(
            child: Opacity(
              opacity: 0,
              child: AndroidView(
                viewType: viewType,
                creationParams: creationParams,
                creationParamsCodec: const StandardMessageCodec(),
                onPlatformViewCreated: _onPlatformViewCreated,
              ),
            ),
          ),
          widget.child,
        ],
      ),
    );
  }
}
