package com.rncamerakit

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.ReadableType
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.bridge.WritableMap
import com.facebook.react.modules.core.PermissionAwareActivity
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

/** Shares the files the system camera writes with the camera app; its own class so it can't clash with the app's. */
class CameraKitFileProvider : FileProvider()

/**
 * Takes a photo or records a video with the phone's camera app (ACTION_IMAGE_CAPTURE or
 * ACTION_VIDEO_CAPTURE) and returns the file, for apps that want the full system camera rather
 * than an embedded Camera view.
 *
 * Options: mediaType ("photo" or "video"), cameraType ("back" or "front"), videoQuality ("low",
 * "medium" or "high"; Android has only low and high), durationLimit (seconds) and sizeLimit (bytes).
 *
 * Resolves with { uri, name, type, size, width, height, duration? }. Rejects with "E_CANCELLED",
 * "E_CAMERA_UNAVAILABLE", "E_PERMISSION_DENIED" or "E_CAPTURE_FAILED".
 *
 * Only used on the UI thread: the constructor, launch, invalidate, the permission callback and
 * onActivityResult all run there, so pending needs no locking. The worker thread only reads values
 * captured before it starts, which never change.
 */
class SystemCamera(private val reactContext: ReactApplicationContext) : BaseActivityEventListener() {

    companion object {
        private const val CAPTURE_REQUEST = 0xCA3E
        private const val PERMISSION_REQUEST = 0xCA3F
        private const val FOLDER = "camerakit"
    }

    private class Request(val promise: Promise, val isVideo: Boolean) {
        var file: File? = null
    }

    // Reading and copying what the camera app saved can take seconds for a video, so it's done here
    // rather than on the main thread.
    private val worker = Executors.newSingleThreadExecutor()

    private var pending: Request? = null

    init {
        reactContext.addActivityEventListener(this)
    }

    /** Runs on the main thread. */
    fun launch(options: ReadableMap?, promise: Promise) {
        UiThreadUtil.assertOnUiThread()
        val activity = reactContext.currentActivity
        if (activity == null) {
            promise.reject("E_CAPTURE_FAILED", "There is no activity to open the camera from")
            return
        }
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            promise.reject("E_CAMERA_UNAVAILABLE", "The device has no camera")
            return
        }
        // Nothing in the app can be tapped while the permission prompt or the camera app is in
        // front, so a request still pending is one whose answer was lost, such as when the activity
        // was recreated during the permission prompt. Let the new request take its place.
        pending?.let { fail(it, "E_CANCELLED", "Another capture started") }
        val request = Request(promise, options.string("mediaType") == "video")
        pending = request

        // An app that declares the CAMERA permission, as this library does unless the app removes
        // it, can only start the capture intents once it's granted.
        if (!declaresCameraPermission(activity) ||
            ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            start(activity, request, options)
            return
        }
        val permissionAware = activity as? PermissionAwareActivity
        if (permissionAware == null) {
            fail(request, "E_PERMISSION_DENIED", "Camera access isn't granted and can't be asked for")
            return
        }
        permissionAware.requestPermissions(arrayOf(Manifest.permission.CAMERA), PERMISSION_REQUEST) { requestCode, _, results ->
            if (requestCode != PERMISSION_REQUEST) {
                return@requestPermissions false
            }
            if (pending === request) {
                val current = reactContext.currentActivity
                when {
                    results.isEmpty() || results[0] != PackageManager.PERMISSION_GRANTED ->
                        fail(request, "E_PERMISSION_DENIED", "Camera access was denied")
                    current == null -> fail(request, "E_CAPTURE_FAILED", "There is no activity to open the camera from")
                    else -> start(current, request, options)
                }
            }
            true
        }
    }

    /** Drops the request in progress and stops listening, when React Native tears the module down. */
    fun invalidate() {
        UiThreadUtil.assertOnUiThread()
        reactContext.removeActivityEventListener(this)
        pending?.file?.delete()
        pending = null
        worker.shutdown()
    }

    private fun declaresCameraPermission(activity: Activity): Boolean = try {
        @Suppress("DEPRECATION")
        val info = activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.contains(Manifest.permission.CAMERA) == true
    } catch (e: Exception) {
        true
    }

    private fun start(activity: Activity, request: Request, options: ReadableMap?) {
        val uri = try {
            val folder = File(reactContext.cacheDir, FOLDER)
            if (!folder.isDirectory && !folder.mkdirs()) {
                throw IOException("Couldn't create $folder")
            }
            val file = File(folder, "${UUID.randomUUID()}.${if (request.isVideo) "mp4" else "jpg"}")
            file.createNewFile()
            request.file = file
            FileProvider.getUriForFile(reactContext, "${reactContext.packageName}.camerakit.fileprovider", file)
        } catch (e: Exception) {
            fail(request, "E_CAPTURE_FAILED", "Couldn't create the file to capture to: ${e.message}")
            return
        }

        val intent = Intent(if (request.isVideo) MediaStore.ACTION_VIDEO_CAPTURE else MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            // ClipData carries the write grant to the camera app on every Android version.
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (request.isVideo) {
                putExtra(MediaStore.EXTRA_VIDEO_QUALITY, if (options.string("videoQuality") in listOf("low", "medium")) 0 else 1)
                val seconds = options.number("durationLimit")?.toInt() ?: 0
                if (seconds > 0) {
                    putExtra(MediaStore.EXTRA_DURATION_LIMIT, seconds)
                }
                val bytes = options.number("sizeLimit")?.toLong() ?: 0L
                if (bytes > 0) {
                    putExtra(MediaStore.EXTRA_SIZE_LIMIT, bytes)
                }
            }
            if (options.string("cameraType") == "front") {
                // Not standard: camera apps that know one of these open the front camera.
                putExtra("android.intent.extras.CAMERA_FACING", 1)
                putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
            }
        }
        try {
            activity.startActivityForResult(intent, CAPTURE_REQUEST)
        } catch (e: ActivityNotFoundException) {
            fail(request, "E_CAMERA_UNAVAILABLE", "There is no camera app to capture with")
        } catch (e: SecurityException) {
            fail(request, "E_PERMISSION_DENIED", "The camera app couldn't be started: ${e.message}")
        } catch (e: Exception) {
            fail(request, "E_CAPTURE_FAILED", "The camera app couldn't be started: ${e.message}")
        }
    }

    override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != CAPTURE_REQUEST) {
            return
        }
        UiThreadUtil.assertOnUiThread()
        val request = pending ?: return
        val file = request.file ?: return
        pending = null
        if (resultCode != Activity.RESULT_OK) {
            file.delete()
            request.promise.reject("E_CANCELLED", "The camera was closed")
            return
        }
        val returned = data?.data
        worker.execute {
            try {
                // Some camera apps record a video to their own place and return its URI instead.
                if (file.length() == 0L && returned != null) {
                    copy(returned, file)
                }
                if (file.length() == 0L) {
                    file.delete()
                    request.promise.reject("E_CAPTURE_FAILED", "The camera app saved nothing")
                    return@execute
                }
                request.promise.resolve(if (request.isVideo) videoData(file, returned) else photoData(file))
            } catch (e: Exception) {
                file.delete()
                request.promise.reject("E_CAPTURE_FAILED", "Couldn't read what the camera captured: ${e.message}")
            }
        }
    }

    private fun copy(from: Uri, to: File) {
        reactContext.contentResolver.openInputStream(from)?.use { input ->
            to.outputStream().use { input.copyTo(it) }
        }
    }

    private fun fileData(file: File, type: String) = Arguments.createMap().apply {
        putString("uri", Uri.fromFile(file).toString())
        putString("name", file.name)
        putString("type", type)
        putDouble("size", file.length().toDouble())
    }

    private fun photoData(file: File): WritableMap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val rotation = ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val turned = rotation in listOf(
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE,
        )
        return fileData(file, "image/jpeg").apply {
            putInt("width", if (turned) bounds.outHeight else bounds.outWidth)
            putInt("height", if (turned) bounds.outWidth else bounds.outHeight)
        }
    }

    private fun videoData(file: File, returned: Uri?): WritableMap {
        val retriever = MediaMetadataRetriever()
        val width: Int
        val height: Int
        val duration: Double
        val type: String
        try {
            retriever.setDataSource(file.path)
            fun number(key: Int) = retriever.extractMetadata(key)?.toLongOrNull() ?: 0L
            val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
            val w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            val h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            width = if (turned) h else w
            height = if (turned) w else h
            duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000.0
            // Camera apps don't all record MP4: low quality is often 3GP, and some record WebM.
            type = listOfNotNull(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
                returned?.let { reactContext.contentResolver.getType(it) },
            ).firstOrNull { it.startsWith("video/") } ?: "video/mp4"
        } finally {
            retriever.release()
        }
        return fileData(withExtensionFor(file, type), type).apply {
            putInt("width", width)
            putInt("height", height)
            putDouble("duration", duration)
        }
    }

    /** The file renamed to the extension of its type, such as .3gp for video/3gpp, when that differs. */
    private fun withExtensionFor(file: File, type: String): File {
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: return file
        if (ext.equals(file.extension, ignoreCase = true)) {
            return file
        }
        val renamed = File(file.parentFile, "${file.nameWithoutExtension}.$ext")
        return if (file.renameTo(renamed)) renamed else file
    }

    private fun fail(request: Request, code: String, message: String) {
        request.file?.delete()
        if (pending === request) {
            pending = null
        }
        request.promise.reject(code, message)
    }

    private fun ReadableMap?.string(key: String): String? =
        if (this != null && hasKey(key) && getType(key) == ReadableType.String) getString(key) else null

    private fun ReadableMap?.number(key: String): Double? =
        if (this != null && hasKey(key) && getType(key) == ReadableType.Number) getDouble(key).takeIf { it.isFinite() } else null
}
