export enum CameraType {
  Front = 'front',
  Back = 'back',
}

const codeFormatAndroid = [
  'code-128',
  'code-39',
  'code-93',
  'codabar',
  'ean-13',
  'ean-8',
  'itf',
  'upc-a',
  'upc-e',
  'qr',
  'pdf-417',
  'aztec',
  'data-matrix',
  'unknown',
] as const;

const codeFormatIOS = [
  'code-128',
  'code-39',
  'code-93',
  'codabar', // only iOS 15.4+
  'ean-13',
  'ean-8',
  'itf-14',
  'upc-e',
  'qr',
  'pdf-417',
  'aztec',
  'data-matrix',
  'code-39-mod-43',
  'interleaved-2of5',
] as const;

export const supportedCodeFormats = Array.from(new Set([...codeFormatAndroid, ...codeFormatIOS]));

type CodeFormatAndroid = (typeof codeFormatAndroid)[number];
type CodeFormatIOS = (typeof codeFormatIOS)[number];

export type CodeFormat = CodeFormatAndroid | CodeFormatIOS | 'unknown';

export type TorchMode = 'on' | 'off';

export type FlashMode = 'on' | 'off' | 'auto';

export type FocusMode = 'on' | 'off';

export type ZoomMode = 'on' | 'off';

export type ResizeMode = 'cover' | 'contain';

export type CaptureData = {
  uri: string;
  name: string;
  height: number;
  width: number;
  // Android only
  id?: string;
  path?: string;
  // iOS only
  size?: number;
};

export type SystemCameraOptions = {
  /** What to capture: a photo (the default) or a video. */
  mediaType?: 'photo' | 'video';
  /** Which camera opens first. Defaults to the back camera. */
  cameraType?: CameraType;
  /** Video quality. Defaults to 'high'. On Android, 'low' and 'medium' both ask for low quality. */
  videoQuality?: 'low' | 'medium' | 'high';
  /** The longest video, in seconds. When left out, iOS stops at 10 minutes and Android has no limit. */
  durationLimit?: number;
  /**
   * The largest video, in bytes: the camera app stops recording at it. Android only, and not every
   * camera app supports it, so check the size of what comes back too.
   */
  sizeLimit?: number;
  /** JPEG quality of a photo, from 0 to 1. iOS only; defaults to 0.9. */
  jpegQuality?: number;
};

export type SystemCameraData = {
  /** A file:// URI of the photo or video, in the app's temporary files. */
  uri: string;
  name: string;
  /** Its MIME type, such as image/jpeg or video/quicktime. */
  type: string;
  /** Its size in bytes. */
  size: number;
  width: number;
  height: number;
  /** A video's length in seconds. */
  duration?: number;
};

/**
 * Error codes launchSystemCamera rejects with: the person closed the camera, the device has no
 * camera (such as the iOS simulator), camera access isn't allowed, or the file couldn't be saved.
 */
export type SystemCameraErrorCode =
  | 'E_CANCELLED'
  | 'E_CAMERA_UNAVAILABLE'
  | 'E_PERMISSION_DENIED'
  | 'E_CAPTURE_FAILED';

export type CameraApi = {
  capture: () => Promise<CaptureData>;
  requestDeviceCameraAuthorization: () => Promise<boolean>;
  checkDeviceCameraAuthorizationStatus: () => Promise<boolean>;
};
