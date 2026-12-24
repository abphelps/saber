import 'package:material_ui/material_ui.dart';
import 'package:one_dollar_unistroke_recognizer/one_dollar_unistroke_recognizer.dart';
import 'package:saber/components/canvas/_canvas_background_painter.dart';
import 'package:saber/components/canvas/_stroke.dart';
import 'package:saber/components/canvas/image/editor_image.dart';
import 'package:saber/components/canvas/inner_canvas.dart';
import 'package:saber/data/editor/editor_core_info.dart';
import 'package:saber/data/editor/page.dart';
import 'package:saber/data/tools/_tool.dart';
import 'package:saber/data/tools/select.dart';
import 'package:sbn/tool_id.dart';

class Canvas extends StatelessWidget {
  const new({
    super.key,
    required this.path,
    required this.page,
    required this.pageIndex,
    required this.textEditing,
    required this.coreInfo,
    required this.currentStroke,
    required this.currentStrokeDetectedShape,
    required this.currentSelection,
    required this.setAsBackground,
    required this.currentTool,
    required this.currentScale,
    this.placeholder = false,
  });

  final String path;
  final EditorPage page;
  final int pageIndex;

  final bool textEditing;
  final EditorCoreInfo coreInfo;
  final Stroke? currentStroke;
  final RecognizedUnistroke? currentStrokeDetectedShape;
  final SelectResult? currentSelection;

  final void Function(EditorImage image)? setAsBackground;

  final Tool currentTool;
  final double currentScale;
  final bool placeholder;

  @override
  Widget build(BuildContext context) {
    return Center(
      child: FittedBox(
        child: DecoratedBox(
          // A crisp outline, since shadows look like smudges on e-ink screens.
          position: .foreground,
          decoration: BoxDecoration(
            border: Border.all(color: CanvasBackgroundPainter.patternColor),
          ),
          child: !placeholder
              ? SizedBox(
                  width: page.size.width,
                  height: page.size.height,
                  child: InnerCanvas(
                    key: page.innerCanvasKey,
                    pageIndex: pageIndex,
                    redrawPageListenable: page,
                    width: page.size.width,
                    height: page.size.height,
                    textEditing: textEditing,
                    coreInfo: coreInfo,
                    currentStroke: currentStroke,
                    currentStrokeDetectedShape: currentStrokeDetectedShape,
                    currentSelection: currentSelection,
                    setAsBackground: setAsBackground,
                    currentToolIsSelect: currentTool.toolId == ToolId.select,
                    currentScale: currentScale,
                  ),
                )
              : SizedBox(width: page.size.width, height: page.size.height),
        ),
      ),
    );
  }
}
