import 'package:onyxsdk_pen/src/onyxsdk_pen_method_channel.dart';
import 'package:plugin_platform_interface/plugin_platform_interface.dart';

abstract class OnyxsdkPenPlatform extends PlatformInterface {
  /// Constructs a OnyxsdkPenPlatform.
  new() : super(token: _token);

  static final _token = Object();

  static OnyxsdkPenPlatform _instance = MethodChannelOnyxsdkPen();

  /// The default instance of [OnyxsdkPenPlatform] to use.
  ///
  /// Defaults to [MethodChannelOnyxsdkPen].
  static OnyxsdkPenPlatform get instance => _instance;

  /// Platform-specific implementations should set this with their own
  /// platform-specific class that extends [OnyxsdkPenPlatform] when
  /// they register themselves.
  static set instance(OnyxsdkPenPlatform instance) {
    PlatformInterface.verifyToken(instance, _token);
    _instance = instance;
  }

  Future<bool> isOnyxDevice() async => false;

  /// Fully refreshes the screen after [delay],
  /// which flashes but clears any ghosting.
  /// This does nothing if this isn't an Onyx device.
  Future<void> refreshScreen({Duration delay = Duration.zero}) async {}

  /// Returns what the pen and screen did recently, for problem reports.
  /// This has times and pen events, but not what was written.
  /// It's null if this isn't an Onyx device.
  Future<String?> getPenReport() async => null;
}
