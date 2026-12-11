import type { TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';
import type { Double, Int32, UnsafeObject } from 'react-native/Libraries/Types/CodegenTypes';

type CaptureData = {
  uri: string;
  name: string;
  height: Int32;
  width: Int32;
  // Android only
  id?: string;
  path?: string;
  // iOS only
  size?: Int32;
};

type SystemCameraData = {
  uri: string;
  name: string;
  type: string;
  size: Double;
  width: Int32;
  height: Int32;
  // Videos only, in seconds
  duration?: Double;
};

export interface Spec extends TurboModule {
  capture(options?: UnsafeObject, tag?: Double): Promise<CaptureData>;
  requestDeviceCameraAuthorization: () => Promise<boolean>;
  checkDeviceCameraAuthorizationStatus: () => Promise<boolean>;
  launchSystemCamera(options: UnsafeObject): Promise<SystemCameraData>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('RNCameraKitModule');
