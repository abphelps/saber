import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:saber/data/editor/editor_core_info.dart';
import 'package:saber/data/file_manager/file_manager.dart';
import 'package:saber/data/flavor_config.dart';
import 'package:saber/i18n/strings.g.dart';
import 'package:saber/pages/editor/editor.dart';

import 'utils/test_editor.dart';
import 'utils/test_mock_channel_handlers.dart';

void main() {
  group('Editor: writing while a note is being saved', () {
    late EditorState editorState;

    setUp(() async {
      TestWidgetsFlutterBinding.ensureInitialized();
      setupMockPathProvider();
      setupMockPrinting();
      setupMockWindowManager();
      FlavorConfig.setup();
      await FileManager.init(shouldWatchRootDirectory: false);
    });

    Future<void> pumpEditor(WidgetTester tester, String path) async {
      await tester.runAsync(() async {
        await FileManager.deleteFile('$path${Editor.extension}');
      });
      await tester.pumpWidget(
        TranslationProvider(
          child: MaterialApp(home: Editor(path: path)),
        ),
      );
      await tester.runAsync(
        () => Future.delayed(const Duration(milliseconds: 200)),
      );
      await tester.pump();
      editorState = tester.state<EditorState>(find.byType(Editor));
      expect(editorState.coreInfo.readOnly, isFalse);
    }

    Future<int> countSavedStrokes(WidgetTester tester, String path) async {
      final saved = await tester.runAsync(
        () => EditorCoreInfo.loadFromFilePath(path),
      );
      return saved!.pages.fold<int>(0, (n, page) => n + page.strokes.length);
    }

    testWidgets('a stroke made during a save is saved next', (tester) async {
      const path = '/save-while-writing';
      await pumpEditor(tester, path);

      editorState.drawTestStroke();
      await tester.runAsync(() async {
        final save = editorState.saveToFile();
        // Let it get as far as writing the file
        await Future(() {});
        editorState.drawTestStroke();
        await save;
        await editorState.saveToFile();
      });
      expect(await countSavedStrokes(tester, path), 2);
      editorState.cancelAutosaveAndMarkSaved();
    });

    testWidgets('an undo during a save is saved next', (tester) async {
      const path = '/undo-while-saving';
      await pumpEditor(tester, path);

      editorState.drawTestStroke();
      await tester.runAsync(editorState.saveToFile);
      editorState.drawTestStroke();
      await tester.runAsync(() async {
        final save = editorState.saveToFile();
        // Let it get as far as writing the file
        await Future(() {});
        editorState.undo();
        await save;
        await editorState.saveToFile();
      });
      expect(await countSavedStrokes(tester, path), 1);
      editorState.cancelAutosaveAndMarkSaved();
    });

    testWidgets('closing during a save keeps the last stroke', (tester) async {
      const path = '/close-while-saving';
      await pumpEditor(tester, path);

      editorState.drawTestStroke();
      await tester.runAsync(() async {
        final save = editorState.saveToFile();
        // Let it get as far as writing the file
        await Future(() {});
        editorState.drawTestStroke();
        await tester.pumpWidget(const SizedBox());
        await save;
        await Future.delayed(const Duration(milliseconds: 500));
      });
      expect(await countSavedStrokes(tester, path), 2);
    });

    testWidgets('a new line height is saved', (tester) async {
      const path = '/line-height';
      await pumpEditor(tester, path);
      editorState.drawTestStroke();
      await tester.runAsync(editorState.saveToFile);

      editorState.coreInfo.lineHeight = 77;
      editorState.autosaveAfterDelay(isInHistory: false);
      await tester.runAsync(editorState.saveToFile);
      final saved = await tester.runAsync(
        () => EditorCoreInfo.loadFromFilePath(path),
      );
      expect(saved!.lineHeight, 77);
      editorState.cancelAutosaveAndMarkSaved();
    });

    testWidgets('leaving the app saves the note', (tester) async {
      const path = '/leave-app';
      await pumpEditor(tester, path);

      editorState.drawTestStroke();
      await tester.runAsync(() async {
        for (final state in const <AppLifecycleState>[
          .inactive,
          .hidden,
          .paused,
        ]) {
          tester.binding.handleAppLifecycleStateChanged(state);
        }
        await Future.delayed(const Duration(milliseconds: 500));
      });
      expect(await countSavedStrokes(tester, path), 1);
      for (final state in const <AppLifecycleState>[
        .hidden,
        .inactive,
        .resumed,
      ]) {
        tester.binding.handleAppLifecycleStateChanged(state);
      }
      editorState.cancelAutosaveAndMarkSaved();
    });
  });
}
