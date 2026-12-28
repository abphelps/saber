import 'package:flutter/gestures.dart';

/// Decides which touches to ignore because the user is writing with a pen,
/// so that a resting hand doesn't scroll the page.
class PenPriority {
  new({required this.isEnabled});

  final bool Function() isEnabled;

  /// How long after the pen was last seen that touches are still ignored.
  static const penTimeout = Duration(milliseconds: 400);

  static bool isPen(PointerEvent event) =>
      event.kind == PointerDeviceKind.stylus ||
      event.kind == PointerDeviceKind.invertedStylus;

  /// The last time the pen touched or hovered over the page.
  Duration? _lastSeen;
  int? _penDown;
  bool get isPenDown => _penDown != null;
  final _touches = <int>{};
  final _ignoredTouches = <int>{};

  /// Whether a new touch should be ignored.
  bool shouldIgnore(PointerDownEvent touch) {
    if (touch.kind != PointerDeviceKind.touch || !isEnabled()) return false;
    if (_penDown != null) return true;
    final lastSeen = _lastSeen;
    return lastSeen != null && touch.timeStamp - lastSeen < penTimeout;
  }

  /// Whether this event is from a touch that is being ignored.
  bool isIgnored(PointerEvent event) => _ignoredTouches.contains(event.pointer);

  /// Must be called with every pointer event on the canvas.
  void onPointerEvent(PointerEvent event) {
    if (isPen(event)) {
      _lastSeen = event.timeStamp;
      if (event is PointerDownEvent) {
        _penDown = event.pointer;
        if (isEnabled()) _ignoredTouches.addAll(_touches);
      } else if (_isEnd(event) && event.pointer == _penDown) {
        _penDown = null;
      }
    } else if (event is PointerDownEvent) {
      if (event.kind != PointerDeviceKind.touch) return;
      _touches.add(event.pointer);
      if (shouldIgnore(event)) _ignoredTouches.add(event.pointer);
    } else if (_isEnd(event)) {
      _touches.remove(event.pointer);
      _ignoredTouches.remove(event.pointer);
    }
  }

  static bool _isEnd(PointerEvent event) =>
      event is PointerUpEvent || event is PointerCancelEvent;
}

/// A [ScaleGestureRecognizer] that follows a [PenPriority].
///
/// Without this, a hand resting on the screen would turn a pen stroke into
/// a two-finger zoom.
class PenPriorityScaleGestureRecognizer extends ScaleGestureRecognizer {
  new({super.debugOwner});

  PenPriority? penPriority;

  final _touches = <int>{};

  @override
  bool isPointerAllowed(PointerDownEvent event) {
    if (penPriority?.shouldIgnore(event) ?? false) return false;
    return super.isPointerAllowed(event);
  }

  @override
  void addAllowedPointer(PointerDownEvent event) {
    if (event.kind == PointerDeviceKind.touch) {
      _touches.add(event.pointer);
    } else if (PenPriority.isPen(event) &&
        (penPriority?.isEnabled() ?? false)) {
      // Drop any touches that landed before the pen.
      for (final pointer in _touches.toList()) {
        handleEvent(
          PointerCancelEvent(
            timeStamp: event.timeStamp,
            pointer: pointer,
            kind: PointerDeviceKind.touch,
            position: event.position,
          ),
        );
      }
    }
    super.addAllowedPointer(event);
  }

  @override
  void handleEvent(PointerEvent event) {
    super.handleEvent(event);
    if (event is PointerUpEvent || event is PointerCancelEvent) {
      _touches.remove(event.pointer);
    }
  }
}
