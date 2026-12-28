import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:onyxsdk_pen/src/onyxsdk_pen_platform_interface.dart';

/// An implementation of [OnyxsdkPenPlatform] that uses method channels.
class MethodChannelOnyxsdkPen extends OnyxsdkPenPlatform {
  /// The method channel used to interact with the native platform.
  @visibleForTesting
  final methodChannel = const MethodChannel('onyxsdk_pen');

  @override
  Future<bool> isOnyxDevice() async {
    final isOnyxDevice = await methodChannel.invokeMethod<bool>('isOnyxDevice');
    return isOnyxDevice ?? false;
  }

  @override
  Future<void> refreshScreen({Duration delay = Duration.zero}) =>
      methodChannel.invokeMethod<void>('refreshScreen', delay.inMilliseconds);

  @override
  Future<String?> getPenReport() =>
      methodChannel.invokeMethod<String>('getPenReport');
}
