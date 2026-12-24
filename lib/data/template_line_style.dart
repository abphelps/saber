import 'dart:math';
import 'dart:ui';

/// How the lines and dots of page templates are drawn.
///
/// Color e-ink screens put red, green and blue filters over a black and white
/// panel, so some gray lines cover the filters unevenly and look rainbow.
/// Which styles look clean depends on the screen, so the user can choose.
///
/// These are saved by index, so only add new ones at the end.
enum TemplateLineStyle {
  darkGray3('Dark grey, thin', Color(0xFF777777), 3),
  gray3('Mid grey, thin', Color(0xFFAAAAAA), 3),
  darkGray6('Dark grey, thick', Color(0xFF777777), 6),
  gray6('Mid grey, thick', Color(0xFFAAAAAA), 6),
  charcoal2('Charcoal, very thin', Color(0xFF444444), 2),
  black1('Black, hairline', Color(0xFF000000), 1),
  black2('Black, very thin', Color(0xFF000000), 2),
  blackDotted('Black dots', Color(0xFF000000), 3, dotGap: 12);

  new(this.label, this.color, this.pixels, {this.dotGap = 0});

  final String label;

  /// The color before inversion.
  final Color color;

  /// The line's width in physical screen pixels.
  ///
  /// Color filters repeat every few pixels, so 3 and 6 pixels cover
  /// each color equally wherever the line lands.
  final int pixels;

  /// The space between dots in physical pixels, or 0 for a solid line.
  final int dotGap;

  /// The side of each dot in the dots template, in physical pixels.
  int get dotPixels => max(3, pixels * 2);
}
