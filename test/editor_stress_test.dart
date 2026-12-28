import 'dart:math';

import 'package:flutter/gestures.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:saber/components/canvas/_stroke.dart';
import 'package:saber/components/canvas/canvas_gesture_detector.dart';
import 'package:saber/components/canvas/interactive_canvas.dart';
import 'package:saber/data/editor/editor_core_info.dart';
import 'package:saber/data/file_manager/file_manager.dart';
import 'package:saber/data/flavor_config.dart';
import 'package:saber/data/prefs.dart';
import 'package:saber/data/tools/eraser.dart';
import 'package:saber/data/tools/highlighter.dart';
import 'package:saber/data/tools/pen.dart';
import 'package:saber/i18n/strings.g.dart';
import 'package:saber/pages/editor/editor.dart';

import 'utils/test_mock_channel_handlers.dart';

/// Writes, scrolls, zooms, rests a hand on the screen, and undoes and redoes,
/// all at random, and checks that every stroke ends up where it should.
///
/// For more or different runs:
/// `flutter test --dart-define=RUNS=100 --dart-define=SEED=500 \
///   test/editor_stress_test.dart`
void main() {
  const runs = int.fromEnvironment('RUNS', defaultValue: 12);
  const firstSeed = int.fromEnvironment('SEED');

  setUp(() async {
    TestWidgetsFlutterBinding.ensureInitialized();
    setupMockPathProvider();
    setupMockPrinting();
    setupMockWindowManager();
    FlavorConfig.setup();
    await FileManager.init(shouldWatchRootDirectory: false);
  });

  testWidgets('Editor: writing right after zooming a little', (tester) async {
    final editor = await _pumpEditor(tester, '/stress-zoom');
    final user = _User(tester, 0);
    await user.zoom(spread: 0.4);
    // The zoom would now snap back to 100% after 200 ms
    for (var i = 0; i < 5; i++) {
      await user.write(isSlow: true);
      user.check();
    }
    editor.cancelAutosaveAndMarkSaved();
  });

  for (var seed = firstSeed; seed < firstSeed + runs; seed++) {
    testWidgets('Editor: random use, seed $seed', (tester) async {
      stows.editorToolbarAlignment.value =
          AxisDirection.values[seed % AxisDirection.values.length];
      final path = '/stress-$seed';
      await _pumpEditor(tester, path);

      final user = _User(tester, seed);
      await user.useRandomly();
      await user.checkSave(path);
      user.editor.cancelAutosaveAndMarkSaved();
    });
  }
}

Future<EditorState> _pumpEditor(WidgetTester tester, String path) async {
  // A Note Air 6C
  tester.view.physicalSize = const Size(1860, 2480);
  tester.view.devicePixelRatio = 1.875;
  addTearDown(tester.view.reset);

  stows.editorFingerDrawing.value = false;
  stows.autoStraightenLines.value = false;

  await tester.runAsync(
    () => FileManager.deleteFile('$path${Editor.extension}'),
  );
  await tester.pumpWidget(
    TranslationProvider(
      child: MaterialApp(home: Editor(path: path)),
    ),
  );
  await tester.runAsync(
    () => Future.delayed(const Duration(milliseconds: 100)),
  );
  await tester.pump();
  return tester.state<EditorState>(find.byType(Editor));
}

class _User(final WidgetTester tester, int seed) {
  final random = Random(seed);
  late final editor = tester.state<EditorState>(find.byType(Editor));

  /// The time of the next pointer event.
  var now = const Duration(seconds: 1);
  final log = <String>[];

  /// The strokes that should be in the note now,
  /// after each change that can be undone.
  final history = <Set<Stroke>>[{}];
  var historyIndex = 0;
  Set<Stroke> get expected => history[historyIndex];
  void change(Set<Stroke> strokes) {
    history.removeRange(historyIndex + 1, history.length);
    history.add(strokes);
    historyIndex++;
  }

  Set<Stroke> get strokes => {
    for (final page in editor.coreInfo.pages) ...page.strokes,
  };

  Future<void> wait(int ms) async {
    now += Duration(milliseconds: ms);
    await tester.pump(Duration(milliseconds: ms));
  }

  void check() {
    final actual = strokes;
    if (actual.length == expected.length && actual.containsAll(expected)) {
      return;
    }
    fail(
      '${expected.length} strokes should be in the note, '
      'but there are ${actual.length}. The last actions were:\n'
      '${log.skip(max(0, log.length - 12)).join('\n')}',
    );
  }

  Rect get _canvas => tester.getRect(find.byType(CanvasGestureDetector));

  /// How the page is scrolled and zoomed.
  Matrix4 get _transform => tester
      .widget<InteractiveCanvasViewer>(find.byType(InteractiveCanvasViewer))
      .transformationController!
      .value
      .clone();

  /// Somewhere on a visible page.
  Offset? _findSpotOnPage() {
    final canvas = _canvas.deflate(60);
    for (var i = 0; i < 50; i++) {
      final spot = Offset(
        canvas.left + random.nextDouble() * canvas.width,
        canvas.top + random.nextDouble() * canvas.height,
      );
      if (editor.onWhichPageIsFocalPoint(spot) != null) return spot;
    }
    return null;
  }

  Future<TestGesture> _down(Offset at, PointerDeviceKind kind) async {
    final gesture = await tester.createGesture(kind: kind);
    await gesture.down(at, timeStamp: now);
    return gesture;
  }

  Future<void> _hover(Offset at) async {
    final gesture = await tester.createGesture(kind: .stylus);
    for (var i = 0; i < 3; i++) {
      await gesture.moveTo(at + Offset(0, 6.0 - i * 2), timeStamp: now);
      await wait(5);
    }
    await gesture.removePointer(timeStamp: now);
  }

  Offset _step(double size) => Offset(
    (random.nextDouble() - 0.5) * size,
    (random.nextDouble() - 0.5) * size,
  );

  /// Writes a stroke, perhaps with a hand on the screen.
  Future<void> write({bool? isSlow}) async {
    final start = _findSpotOnPage();
    if (start == null) return;
    final before = editor.coreInfo.pages.isEmpty ? <Stroke>{} : strokes;
    final handAt = switch (random.nextInt(4)) {
      0 => 'before',
      1 => 'during',
      _ => null,
    };
    final tool = random.nextInt(5) == 0
        ? Highlighter.currentHighlighter
        : Pen.currentPen;
    editor.currentTool = tool;
    final hovers = random.nextBool();
    log.add('write at $start, hand: $handAt, hovers: $hovers');
    await tester.pump();

    final hands = <TestGesture>[];
    Future<void> putHandDown() async {
      for (var i = 0; i <= random.nextInt(3); i++) {
        final spot = start + const Offset(60, 120) + _step(80);
        if (_canvas.contains(spot)) hands.add(await _down(spot, .touch));
      }
    }

    if (handAt == 'before') {
      await putHandDown();
      await wait(random.nextInt(60));
    }
    if (hovers) await _hover(start);

    final scrollBefore = _transform;
    final pen = await _down(start, .stylus);
    var position = start;
    // At least far enough that it isn't rejected as an empty stroke
    final steps = 2 + random.nextInt(12);
    isSlow ??= random.nextInt(4) == 0;
    for (var i = 0; i < steps; i++) {
      await wait(random.nextInt(isSlow ? 60 : 12));
      if (handAt == 'during' && i == steps ~/ 2) await putHandDown();
      position += const Offset(4, 3) + _step(20);
      await pen.moveTo(position, timeStamp: now);
      for (final hand in hands) {
        await hand.moveBy(_step(4), timeStamp: now);
      }
    }
    await wait(random.nextInt(8));
    if (_transform != scrollBefore) {
      fail('The page moved during a stroke:\n${log.join('\n')}');
    }
    await pen.up(timeStamp: now);
    if (random.nextBool()) await wait(random.nextInt(100));
    for (final hand in hands) {
      await hand.up(timeStamp: now);
    }
    await tester.pump();

    final added = strokes.difference(before);
    if (added.length != 1) {
      fail(
        'One stroke should have been added, not ${added.length}:\n'
        '${log.skip(max(0, log.length - 12)).join('\n')}',
      );
    }
    change({...expected, ...added});
  }

  Future<void> erase() async {
    final all = strokes.toList();
    if (all.isEmpty) return;
    final start = _findSpotOnPage();
    if (start == null) return;
    log.add('erase at $start');
    final before = strokes;
    editor.currentTool = Eraser();
    await tester.pump();
    final pen = await _down(start, .stylus);
    var position = start;
    for (var i = 0; i < 10; i++) {
      await wait(5);
      position += Offset(random.nextDouble() * 40, random.nextDouble() * 40);
      await pen.moveTo(position, timeStamp: now);
    }
    await pen.up(timeStamp: now);
    await tester.pump();
    final after = strokes;
    if (!before.containsAll(after)) fail('Erasing added strokes');
    if (after.length < before.length) {
      change(after);
    } else {
      // Even an attempt to erase prevents redoing
      history.removeRange(historyIndex + 1, history.length);
    }
  }

  Future<void> scroll() async {
    log.add('scroll');
    final finger = await _down(_canvas.center, .touch);
    final direction = random.nextBool() ? 1.0 : -1.0;
    for (var i = 0; i < 2 + random.nextInt(8); i++) {
      await wait(random.nextInt(16) + 1);
      await finger.moveBy(
        Offset(0, direction * random.nextInt(60)),
        timeStamp: now,
      );
    }
    await finger.up(timeStamp: now);
  }

  Future<void> zoom({double? spread}) async {
    log.add('zoom');
    final center = _canvas.center;
    final a = await _down(center - const Offset(0, 80), .touch);
    final b = await _down(center + const Offset(0, 80), .touch);
    spread ??= random.nextDouble() * 16 - 6;
    for (var i = 0; i < 6; i++) {
      await wait(8);
      await a.moveBy(Offset(0, -spread), timeStamp: now);
      await b.moveBy(Offset(0, spread), timeStamp: now);
    }
    await a.up(timeStamp: now);
    await b.up(timeStamp: now);
  }

  Future<void> undo() async {
    log.add('undo');
    editor.undo();
    if (historyIndex > 0) historyIndex--;
    await tester.pump();
  }

  Future<void> redo() async {
    log.add('redo');
    editor.redo();
    if (historyIndex < history.length - 1) historyIndex++;
    await tester.pump();
  }

  Future<void> useRandomly() async {
    for (var i = 0; i < 80; i++) {
      switch (random.nextInt(16)) {
        case < 8:
          await write();
        case 8:
          await erase();
        case 9 || 10:
          await scroll();
        case 11:
          await zoom();
        case 12 || 13:
          await undo();
        case 14:
          await redo();
        case 15:
          await wait(random.nextInt(1500));
      }
      // Writing quickly leaves no time between strokes
      if (random.nextInt(3) != 0) await wait(random.nextInt(300));
      check();
    }
  }

  /// Checks that the note is the same after saving and opening it.
  Future<void> checkSave(String path) async {
    await wait(1000);
    await tester.runAsync(editor.saveToFile);
    final saved = (await tester.runAsync(
      () => EditorCoreInfo.loadFromFilePath(path),
    ))!;
    List<String> describe(EditorCoreInfo note) => [
      for (final page in note.pages)
        for (final stroke in page.strokes)
          // Points that are too close together may be left out,
          // but never the first one.
          '${stroke.pageIndex} ${stroke.toolId} ${stroke.color} '
              '${stroke.points.first.dx.round()} '
              '${stroke.points.first.dy.round()}',
    ];
    expect(describe(saved), describe(editor.coreInfo));
  }
}
