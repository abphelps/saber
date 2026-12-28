import 'dart:math';

import 'package:material_ui/material_ui.dart';
import 'package:onyxsdk_pen/onyxsdk_pen.dart';
import 'package:saber/data/editor/page.dart';
import 'package:saber/data/extensions/matrix4_extensions.dart';
import 'package:saber/data/tools/_tool.dart';
import 'package:saber/data/tools/laser_pointer.dart';
import 'package:saber/data/tools/pen.dart';
import 'package:saber/data/tools/select.dart';
import 'package:sbn/tool_id.dart';

/// Tells the fast pen layer that something on top of a page has changed,
/// because the screen won't show it until the live ink is paused.
final onyxPageChanges = OnyxPageChanges._();

class OnyxPageChanges extends ChangeNotifier {
  new _();

  void notify() => notifyListeners();
}

/// The Onyx fast pen layer for the whole editor canvas.
///
/// The Onyx SDK only supports one raw drawing session at a time,
/// so there must be only one of these, not one per page.
class OnyxPenOverlay extends StatelessWidget {
  const new({
    super.key,
    required this.currentTool,
    required this.transformationController,
    required this.pages,
    required this.enabled,
    required this.child,
  });

  final Tool currentTool;
  final TransformationController transformationController;

  final List<EditorPage> pages;

  /// Whether the fast pen may draw at all, e.g. false for read-only notes.
  final bool enabled;

  final Widget child;

  OnyxStrokeStyle get _strokeStyle {
    // Don't draw over dialogs or menus on top of the editor.
    if (!enabled) return OnyxStrokeStyle.disabled;
    return switch (currentTool.toolId) {
      ToolId.fountainPen => OnyxStrokeStyle.brush,
      ToolId.ballpointPen => OnyxStrokeStyle.pen,
      ToolId.highlighter => OnyxStrokeStyle.marker,
      ToolId.pencil => OnyxStrokeStyle.pencil,
      // The fast pen holds the screen, so turn it off once there is
      // a selection to let the selected strokes be seen as they're dragged.
      ToolId.select =>
        (currentTool as Select).doneSelecting
            ? OnyxStrokeStyle.disabled
            : OnyxStrokeStyle.pen,
      ToolId.laserPointer => OnyxStrokeStyle.pen,
      _ => OnyxStrokeStyle.disabled,
    };
  }

  /// The stroke width in physical screen pixels.
  double _strokeWidth(double pixelsPerPageUnit) {
    final tool = currentTool;
    if (tool is! Pen) return 3;

    final width = tool.options.size * pixelsPerPageUnit;
    if (tool.toolId == ToolId.fountainPen) {
      // The Onyx brush draws `2 * width * sqrt(pressure)`,
      // but Saber draws `size * (0.5 + pressure)`.
      // Dividing by sqrt(2) makes them equal at medium pressure,
      // and within 6% of each other from 25% to full pressure.
      return width / sqrt2;
    }
    return width;
  }

  /// Where each visible page is, so that ink stays off the menus.
  List<Rect> _getPageRegions() => [
    for (final page in pages)
      if (page.innerCanvasKey.currentContext?.findRenderObject()
          case final RenderBox box when box.attached && box.hasSize)
        MatrixUtils.transformRect(
          box.getTransformTo(null),
          Offset.zero & box.size,
        ),
  ];

  @override
  Widget build(BuildContext context) {
    // The width of a page in page units, which is scaled to fit the canvas.
    final pageWidth = pages.isEmpty
        ? EditorPage.defaultWidth
        : pages.first.size.width;
    final pageChanges = Listenable.merge([onyxPageChanges, ...pages]);
    final isCurrentRoute = ModalRoute.of(context)?.isCurrent ?? true;
    final devicePixelRatio = MediaQuery.devicePixelRatioOf(context);
    final tool = currentTool;

    return LayoutBuilder(
      builder: (context, constraints) => AnimatedBuilder(
        animation: transformationController,
        child: child,
        builder: (context, child) => OnyxSdkPenArea(
          refreshDelay: const Duration(seconds: 1),
          strokeStyle: isCurrentRoute ? _strokeStyle : OnyxStrokeStyle.disabled,
          strokeColor: switch (tool) {
            Pen() => tool.color,
            LaserPointer() => LaserPointer.outerColor,
            _ => Colors.black,
          },
          strokeWidth: _strokeWidth(
            // Pages are never stretched to fill a wider canvas
            min(1, constraints.maxWidth / pageWidth) *
                transformationController.value.approxScale *
                devicePixelRatio,
          ),
          viewport: transformationController,
          pageChanges: pageChanges,
          getDrawableRegions: _getPageRegions,
          child: child!,
        ),
      ),
    );
  }
}
