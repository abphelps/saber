import 'package:material_ui/material_ui.dart';
import 'package:saber/components/canvas/_canvas_background_painter.dart';
import 'package:saber/data/prefs.dart';
import 'package:saber/data/template_line_style.dart';
import 'package:sbn/canvas_background_pattern.dart';

/// Shows every [TemplateLineStyle] at its real size,
/// so that the one that looks best on this screen can be picked.
class const TemplateLineStylePage({super.key}) extends StatelessWidget {
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Template lines')),
      body: ValueListenableBuilder(
        valueListenable: stows.templateLineStyle,
        builder: (context, selected, _) => GridView.extent(
          maxCrossAxisExtent: 480,
          childAspectRatio: 1.9,
          padding: const .all(8),
          mainAxisSpacing: 8,
          crossAxisSpacing: 8,
          children: [
            for (final style in TemplateLineStyle.values)
              _StyleSample(style: style, selected: style == selected),
          ],
        ),
      ),
    );
  }
}

class const _StyleSample({
  required final TemplateLineStyle style,
  required final bool selected,
}) extends StatelessWidget {
  @override
  Widget build(BuildContext context) {
    final colorScheme = ColorScheme.of(context);
    final devicePixelRatio = MediaQuery.devicePixelRatioOf(context);

    Widget sample(CanvasBackgroundPattern pattern) => Expanded(
      child: SizedBox.expand(
        child: CustomPaint(
          painter: CanvasBackgroundPainter(
            invert: false,
            backgroundColor: Colors.white,
            backgroundPattern: pattern,
            lineHeight: 24,
            lineThickness: Stows.defaultLineThickness,
            lineStyle: style,
            pixelsPerUnit: () => devicePixelRatio,
          ),
        ),
      ),
    );

    return InkWell(
      onTap: () => stows.templateLineStyle.value = style,
      child: DecoratedBox(
        decoration: BoxDecoration(
          border: Border.all(
            color: colorScheme.onSurface,
            width: selected ? 4 : 1,
          ),
        ),
        child: Padding(
          padding: const .all(8),
          child: Column(
            crossAxisAlignment: .start,
            children: [
              Text(
                '${style.index + 1}. ${style.label}${selected ? ' (in use)' : ''}',
              ),
              Expanded(
                child: Row(
                  children: [
                    sample(.lined),
                    const SizedBox(width: 12),
                    sample(.grid),
                    const SizedBox(width: 12),
                    sample(.dots),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
