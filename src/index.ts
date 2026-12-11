import { NativeModules } from 'react-native';

import Camera from './Camera';
import NativeCameraKitModule from './specs/NativeCameraKitModule';
import {
  CameraType,
  type CameraApi,
  type CaptureData,
  type FlashMode,
  type FocusMode,
  type TorchMode,
  type ZoomMode,
  type ResizeMode,
  type CodeFormat,
  type SystemCameraOptions,
  type SystemCameraData,
  type SystemCameraErrorCode,
} from './types';

const { CameraKit } = NativeModules;

// Start with portrait/pointing up, increment while moving counter-clockwise
export const Orientation = {
  PORTRAIT: 0, // ⬆️
  LANDSCAPE_LEFT: 1, // ⬅️
  PORTRAIT_UPSIDE_DOWN: 2, // ⬇️
  LANDSCAPE_RIGHT: 3, // ➡️
};

/**
 * Takes a photo or records a video with the system camera, the full camera screen of iOS or of the
 * phone's camera app on Android, rather than an embedded Camera view. Asks for camera access when
 * it hasn't been asked yet. Rejects with a SystemCameraErrorCode as the error's code.
 *
 * iOS needs NSCameraUsageDescription in the app's Info.plist, and NSMicrophoneUsageDescription for
 * videos. The file is in the app's temporary files; delete it once it's no longer needed.
 */
export const launchSystemCamera = (options: SystemCameraOptions = {}): Promise<SystemCameraData> =>
  NativeCameraKitModule.launchSystemCamera(options);

export default CameraKit;

export { Camera, CameraType };
export type {
    TorchMode,
    FlashMode,
    FocusMode,
    ZoomMode,
    CameraApi,
    CaptureData,
    ResizeMode,
    CodeFormat,
    SystemCameraOptions,
    SystemCameraData,
    SystemCameraErrorCode,
};
