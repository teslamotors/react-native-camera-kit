//
//  SystemCamera.swift
//  ReactNativeCameraKit
//
//  Takes a photo or records a video with the system camera (UIImagePickerController) and returns
//  the file, for apps that want the full system camera rather than an embedded Camera view.
//

import AVFoundation
import Foundation
import React
import UIKit
import UniformTypeIdentifiers

@objc(CKSystemCamera) public class SystemCamera: NSObject, UIImagePickerControllerDelegate,
    UINavigationControllerDelegate, UIAdaptivePresentationControllerDelegate
{
    // UIImagePickerController keeps only a weak reference to its delegate.
    // current and the instance state below are only read and written on the main queue; the
    // background work in finishInBackground only uses values captured before it starts.
    private static var current: SystemCamera?

    // How long to wait for another screen to finish closing before the camera can be shown.
    private static let presentRetryDelay: TimeInterval = 0.25
    private static let presentAttempts = 8

    private let options: NSDictionary
    private var resolve: RCTPromiseResolveBlock?
    private var reject: RCTPromiseRejectBlock?
    private weak var picker: UIImagePickerController?
    // Set once the person has taken the photo or video, while it's being saved.
    private var isSaving = false

    private init(options: NSDictionary,
                 resolve: @escaping RCTPromiseResolveBlock,
                 reject: @escaping RCTPromiseRejectBlock) {
        self.options = options
        self.resolve = resolve
        self.reject = reject
    }

    /**
     * Options:
     * - mediaType: "photo" (default) or "video"
     * - cameraType: "back" (default) or "front"
     * - videoQuality: "low", "medium" or "high" (default)
     * - durationLimit: the longest video in seconds; when left out, iOS stops at 10 minutes
     * - jpegQuality: 0 to 1, for photos (default 0.9)
     *
     * Videos need NSMicrophoneUsageDescription in the app's Info.plist, as well as
     * NSCameraUsageDescription.
     *
     * Resolves with { uri, name, type, size, width, height, duration? }. Rejects with
     * "E_CANCELLED" when the person closes the camera, "E_CAMERA_UNAVAILABLE" without a camera
     * that can take the media type (such as on the simulator), "E_PERMISSION_DENIED" when camera
     * access isn't allowed, and "E_CAPTURE_FAILED" when the camera can't be shown or the file can't
     * be read or written.
     */
    @objc public static func launch(options: NSDictionary,
                                    resolve: @escaping RCTPromiseResolveBlock,
                                    reject: @escaping RCTPromiseRejectBlock) {
        DispatchQueue.main.async {
            let camera = SystemCamera(options: options, resolve: resolve, reject: reject)
            guard UIImagePickerController.isSourceTypeAvailable(.camera) else {
                reject("E_CAMERA_UNAVAILABLE", "The device has no camera", nil)
                return
            }
            // Asking for a type the camera can't take raises an exception that can't be caught.
            guard UIImagePickerController.availableMediaTypes(for: .camera)?.contains(camera.mediaType) == true else {
                reject("E_CAMERA_UNAVAILABLE", "The camera can't take \(camera.isVideo ? "videos" : "photos")", nil)
                return
            }
            if let previous = current {
                if previous.isSaving || previous.picker?.presentingViewController != nil {
                    reject("E_CAPTURE_FAILED", "The camera is already open or still saving", nil)
                    return
                }
                // The earlier request is still asking for access or never got the camera on screen.
                previous.finish(code: "E_CANCELLED", message: "Another capture started")
            }
            current = camera
            switch AVCaptureDevice.authorizationStatus(for: .video) {
            case .authorized:
                camera.present(attempt: 1)
            case .notDetermined:
                AVCaptureDevice.requestAccess(for: .video) { granted in
                    DispatchQueue.main.async {
                        if granted {
                            camera.present(attempt: 1)
                        } else {
                            camera.finish(code: "E_PERMISSION_DENIED", message: "Camera access was denied")
                        }
                    }
                }
            default:
                camera.finish(code: "E_PERMISSION_DENIED", message: "Camera access is not allowed")
            }
        }
    }

    private var isVideo: Bool {
        (options["mediaType"] as? String) == "video"
    }

    private var mediaType: String {
        isVideo ? UTType.movie.identifier : UTType.image.identifier
    }

    private var jpegQuality: CGFloat {
        (options["jpegQuality"] as? Double).map { CGFloat(min(max($0, 0), 1)) } ?? 0.9
    }

    private func present(attempt: Int) {
        dispatchPrecondition(condition: .onQueue(.main))
        guard SystemCamera.current === self else {
            return
        }
        guard let presenter = RCTPresentedViewController() else {
            finish(code: "E_CAPTURE_FAILED", message: "No view controller to present the camera from")
            return
        }
        // While another screen is closing, presenting fails without calling back, so wait for it.
        if presenter.presentedViewController != nil || presenter.isBeingDismissed {
            if attempt < SystemCamera.presentAttempts {
                DispatchQueue.main.asyncAfter(deadline: .now() + SystemCamera.presentRetryDelay) {
                    self.present(attempt: attempt + 1)
                }
            } else {
                finish(code: "E_CAPTURE_FAILED", message: "Another screen is in the way of the camera")
            }
            return
        }
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.mediaTypes = [mediaType]
        if (options["cameraType"] as? String) == "front",
           UIImagePickerController.isCameraDeviceAvailable(.front) {
            picker.cameraDevice = .front
        }
        if isVideo {
            picker.cameraCaptureMode = .video
            switch options["videoQuality"] as? String {
            case "low": picker.videoQuality = .typeLow
            case "medium": picker.videoQuality = .typeMedium
            default: picker.videoQuality = .typeHigh
            }
            if let limit = options["durationLimit"] as? Double, limit.isFinite, limit > 0 {
                picker.videoMaximumDuration = limit
            }
        }
        picker.delegate = self
        picker.presentationController?.delegate = self
        self.picker = picker
        presenter.present(picker, animated: true)
    }

    // MARK: - UIImagePickerControllerDelegate

    public func imagePickerController(_ picker: UIImagePickerController,
                                      didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
        isSaving = true
        if isVideo {
            // The recording is in a temporary folder the system may clear once the camera closes,
            // so it's moved out first.
            let saved = Result { try self.keepVideo(info) }
            picker.dismiss(animated: true) {
                self.finishInBackground {
                    switch saved {
                    case .success(let url): return .success(self.videoData(url))
                    case .failure(let error): return .failure(error as? CaptureError ?? CaptureError(message: error.localizedDescription))
                    }
                }
            }
        } else {
            let image = info[.originalImage] as? UIImage
            let quality = jpegQuality
            picker.dismiss(animated: true) {
                self.finishInBackground { self.savePhoto(image, quality: quality) }
            }
        }
    }

    public func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
        picker.dismiss(animated: true) {
            self.finish(code: "E_CANCELLED", message: "The camera was closed")
        }
    }

    // Swiping the camera down closes it without imagePickerControllerDidCancel.
    public func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        finish(code: "E_CANCELLED", message: "The camera was closed")
    }

    // MARK: - Files

    private struct CaptureError: Error {
        let message: String
    }

    private func outputURL(extension ext: String) throws -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("camerakit", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        } catch {
            throw CaptureError(message: "Couldn't create \(folder.path): \(error.localizedDescription)")
        }
        return folder.appendingPathComponent("\(UUID().uuidString).\(ext)")
    }

    private func fileSize(_ url: URL) -> Double {
        let size = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber) ?? nil
        return size?.doubleValue ?? 0
    }

    /** Encodes the photo as JPEG and writes it; slow for a full-size photo, so not on the main thread. */
    private func savePhoto(_ image: UIImage?, quality: CGFloat) -> Result<[String: Any], CaptureError> {
        guard let image = image else {
            return .failure(CaptureError(message: "The camera returned no photo"))
        }
        guard let data = image.jpegData(compressionQuality: quality) else {
            return .failure(CaptureError(message: "Couldn't encode the photo as JPEG"))
        }
        do {
            let url = try outputURL(extension: "jpg")
            try data.write(to: url)
            return .success([
                "uri": url.absoluteString,
                "name": url.lastPathComponent,
                "type": "image/jpeg",
                "size": Double(data.count),
                "width": Int((image.size.width * image.scale).rounded()),
                "height": Int((image.size.height * image.scale).rounded()),
            ])
        } catch let error as CaptureError {
            return .failure(error)
        } catch {
            return .failure(CaptureError(message: "Couldn't save the photo: \(error.localizedDescription)"))
        }
    }

    /** Moves the recording to the library's own folder, or copies it where it can't be moved. */
    private func keepVideo(_ info: [UIImagePickerController.InfoKey: Any]) throws -> URL {
        guard let recorded = info[.mediaURL] as? URL else {
            throw CaptureError(message: "The camera returned no video")
        }
        let url = try outputURL(extension: recorded.pathExtension.isEmpty ? "mov" : recorded.pathExtension.lowercased())
        do {
            try FileManager.default.moveItem(at: recorded, to: url)
        } catch {
            do {
                try FileManager.default.copyItem(at: recorded, to: url)
            } catch {
                throw CaptureError(message: "Couldn't save the video: \(error.localizedDescription)")
            }
        }
        return url
    }

    /** The video's details; reads the file, so not on the main thread. */
    private func videoData(_ url: URL) -> [String: Any] {
        let asset = AVURLAsset(url: url)
        var width = 0
        var height = 0
        if let track = asset.tracks(withMediaType: .video).first {
            let size = track.naturalSize.applying(track.preferredTransform)
            width = Int(abs(size.width).rounded())
            height = Int(abs(size.height).rounded())
        }
        let seconds = CMTimeGetSeconds(asset.duration)
        let type = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "video/quicktime"
        return [
            "uri": url.absoluteString,
            "name": url.lastPathComponent,
            "type": type,
            "size": fileSize(url),
            "width": width,
            "height": height,
            "duration": seconds.isFinite ? seconds : 0,
        ]
    }

    // MARK: - Settling the promise once, on the main thread

    private func finishInBackground(_ work: @escaping () -> Result<[String: Any], CaptureError>) {
        DispatchQueue.global(qos: .userInitiated).async {
            let result = work()
            DispatchQueue.main.async {
                switch result {
                case .success(let data): self.finish(data: data)
                case .failure(let error): self.finish(code: "E_CAPTURE_FAILED", message: error.message)
                }
            }
        }
    }

    private func finish(data: [String: Any]) {
        dispatchPrecondition(condition: .onQueue(.main))
        resolve?(data)
        settle()
    }

    private func finish(code: String, message: String) {
        dispatchPrecondition(condition: .onQueue(.main))
        reject?(code, message, nil)
        settle()
    }

    private func settle() {
        resolve = nil
        reject = nil
        if SystemCamera.current === self {
            SystemCamera.current = nil
        }
    }
}
