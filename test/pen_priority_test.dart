import 'package:flutter/gestures.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:saber/components/canvas/interactive_canvas.dart';
import 'package:saber/components/canvas/pen_priority.dart';

/// Drawing is only allowed above this, i.e. below it is off the page.
const _pageBottom = 300.0;

void main() {
  late TransformationController controller;
  late PointerDeviceKind lastKind;
  late List<String> log;
  late bool isEnabled;

  setUp(() {
    controller = TransformationController();
    lastKind = .touch;
    log = [];
    isEnabled = true;
  });

  Future<void> pumpCanvas(WidgetTester tester) async {
    final penPriority = PenPriority(isEnabled: () => isEnabled);
    void onPointer(PointerEvent event) {
      final isIgnored = penPriority.isIgnored(event);
      penPriority.onPointerEvent(event);
      if (!isIgnored && !penPriority.isIgnored(event)) lastKind = event.kind;
    }

    await tester.pumpWidget(
      Directionality(
        textDirection: .ltr,
        child: Listener(
          onPointerDown: onPointer,
          onPointerMove: onPointer,
          onPointerUp: onPointer,
          onPointerHover: onPointer,
          child: InteractiveCanvasViewer.builder(
            transformationController: controller,
            penPriority: penPriority,
            isPenGesture: () => lastKind == .stylus,
            isDrawGesture: (details) =>
                details.pointerCount == 1 &&
                lastKind == .stylus &&
                details.localFocalPoint.dy < _pageBottom,
            onDrawStart: (details) =>
                log.add('start ${details.localFocalPoint.dy.round()}'),
            onDrawUpdate: (_) => log.add('update'),
            onDrawEnd: (_) => log.add('end'),
            builder: (_, _) => const SizedBox(width: 800, height: 5000),
          ),
        ),
      ),
    );
  }

  double scrollY() => controller.value.getTranslation().y;

  /// The timestamp of the next pointer event.
  var time = Duration.zero;

  Future<TestGesture> down(
    WidgetTester tester,
    Offset position,
    PointerDeviceKind kind,
  ) async {
    final gesture = await tester.createGesture(kind: kind);
    await gesture.down(position, timeStamp: time);
    return gesture;
  }

  /// Drags upwards, returning without lifting.
  Future<TestGesture> drag(
    WidgetTester tester,
    Offset from,
    PointerDeviceKind kind,
  ) async {
    final gesture = await down(tester, from, kind);
    for (int i = 0; i < 5; i++) {
      time += const Duration(milliseconds: 16);
      await gesture.moveBy(const Offset(0, -20), timeStamp: time);
      await tester.pump(const Duration(milliseconds: 16));
    }
    return gesture;
  }

  testWidgets('A finger scrolls', (tester) async {
    await pumpCanvas(tester);
    final finger = await drag(tester, const Offset(400, 500), .touch);
    await finger.up(timeStamp: time);
    await tester.pumpAndSettle();
    expect(scrollY(), lessThan(-50));
    expect(log, isEmpty);
  });

  testWidgets('A pen that stays off the page does nothing', (tester) async {
    await pumpCanvas(tester);
    final pen = await drag(tester, const Offset(400, 550), .stylus);
    await pen.up(timeStamp: time);
    await tester.pumpAndSettle();
    expect(scrollY(), 0);
    expect(log, isEmpty);
  });

  testWidgets('A pen starts drawing when it reaches the page', (tester) async {
    await pumpCanvas(tester);
    final pen = await drag(tester, const Offset(400, 330), .stylus);
    await pen.up(timeStamp: time);
    await tester.pumpAndSettle();
    expect(scrollY(), 0);
    expect(log.first, 'start 290');
    expect(log, contains('update'));
    expect(log.last, 'end');
  });

  testWidgets('A pen coming near stops the page gliding', (tester) async {
    await pumpCanvas(tester);
    final finger = await drag(tester, const Offset(400, 500), .touch);
    await finger.up(timeStamp: time);
    await tester.pump(const Duration(milliseconds: 16));
    final duringGlide = scrollY();
    await tester.pump(const Duration(milliseconds: 16));
    expect(scrollY(), lessThan(duringGlide));

    final pen = await tester.createGesture(kind: .stylus);
    await pen.addPointer(location: const Offset(400, 200));
    await pen.moveTo(const Offset(400, 210));
    final stopped = scrollY();
    await tester.pump(const Duration(milliseconds: 100));
    expect(scrollY(), stopped);
    await pen.removePointer();
  });

  testWidgets('A hand that lands during a stroke is ignored', (tester) async {
    await pumpCanvas(tester);
    final pen = await drag(tester, const Offset(400, 250), .stylus);
    final hand = await drag(tester, const Offset(500, 500), .touch);
    await pen.moveBy(const Offset(0, -20), timeStamp: time);
    await pen.up(timeStamp: time);
    await hand.up(timeStamp: time);
    await tester.pumpAndSettle();
    expect(scrollY(), 0);
    expect(controller.value.getMaxScaleOnAxis(), 1);
    expect(log.where((e) => e.startsWith('start')), hasLength(1));
    expect(log.where((e) => e == 'end'), hasLength(1));
    expect(log.last, 'end');
  });

  testWidgets('A hand that lands before a stroke is dropped', (tester) async {
    await pumpCanvas(tester);
    final hand = await down(tester, const Offset(500, 500), .touch);
    final hand2 = await down(tester, const Offset(560, 520), .touch);
    final pen = await drag(tester, const Offset(400, 250), .stylus);
    await hand.moveBy(const Offset(0, -100), timeStamp: time);
    await hand2.moveBy(const Offset(0, 50), timeStamp: time);
    await pen.up(timeStamp: time);
    await hand.up(timeStamp: time);
    await hand2.up(timeStamp: time);
    await tester.pumpAndSettle();
    expect(scrollY(), 0);
    expect(controller.value.getMaxScaleOnAxis(), 1);
    expect(log.where((e) => e.startsWith('start')), hasLength(1));
    expect(log.last, 'end');

    // The canvas still works afterwards
    time += PenPriority.penTimeout;
    final finger = await drag(tester, const Offset(400, 500), .touch);
    await finger.up(timeStamp: time);
    await tester.pumpAndSettle();
    expect(scrollY(), lessThan(-50));
  });

  group('PenPriority', () {
    PointerDownEvent touchAt(int ms) => PointerDownEvent(
      timeStamp: Duration(milliseconds: ms),
      pointer: ms,
    );
    PointerHoverEvent hoverAt(int ms) => PointerHoverEvent(
      timeStamp: Duration(milliseconds: ms),
      kind: .stylus,
    );

    test('ignores touches until just after the pen leaves', () {
      final penPriority = PenPriority(isEnabled: () => isEnabled);
      expect(penPriority.shouldIgnore(touchAt(0)), isFalse);
      penPriority.onPointerEvent(hoverAt(1000));
      expect(penPriority.shouldIgnore(touchAt(1300)), isTrue);
      expect(penPriority.shouldIgnore(touchAt(1500)), isFalse);
    });

    test('ignores nothing when turned off', () {
      isEnabled = false;
      final penPriority = PenPriority(isEnabled: () => isEnabled);
      penPriority.onPointerEvent(hoverAt(1000));
      expect(penPriority.shouldIgnore(touchAt(1100)), isFalse);
    });
  });
}
