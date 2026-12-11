package com.rncamerakit

import com.facebook.react.bridge.*
import com.facebook.react.uimanager.UIManagerHelper

import com.rncamerakit.NativeCameraKitModuleSpec

/**
 * Native module for interacting with the camera in React Native applications.
 *
 * This module provides methods to capture photos using the camera and constants
 * related to camera orientation.
 *
 * @param reactContext The application's ReactApplicationContext.
 */
class RNCameraKitModule(private val reactContext: ReactApplicationContext) : NativeCameraKitModuleSpec(reactContext) {

    companion object {
        // Constants for camera orientation
        /**
         * Represents the portrait orientation with the top of the device up.
         */
        const val PORTRAIT = 0 // ⬆️

        /**
         * Represents the landscape orientation with the left side of the device up.
         */
        const val LANDSCAPE_LEFT = 1 // ⬅️

        /**
         * Represents the portrait orientation with the bottom of the device up.
         */
        const val PORTRAIT_UPSIDE_DOWN = 2 // ⬇️

        /**
         * Represents the landscape orientation with the right side of the device up.
         */
        const val LANDSCAPE_RIGHT = 3 // ➡️

        const val REACT_CLASS = "RNCameraKitModule"
    }

    override fun getName(): String {
        return REACT_CLASS
    }

    /**
     * Provides constants related to camera orientation.
     *
     * @return A map containing camera orientation constants.
     */
    override fun getConstants(): Map<String, Any> {
        return hashMapOf(
            "PORTRAIT" to PORTRAIT,
            "PORTRAIT_UPSIDE_DOWN" to PORTRAIT_UPSIDE_DOWN,
            "LANDSCAPE_LEFT" to LANDSCAPE_LEFT,
            "LANDSCAPE_RIGHT" to LANDSCAPE_RIGHT
        )
    }

    override fun requestDeviceCameraAuthorization(promise: Promise?) = Unit

    override fun checkDeviceCameraAuthorizationStatus(promise: Promise?) = Unit

    /**
     * Captures a photo using the camera.
     *
     * @param options The options for the capture operation.
     * @param tag The tag of the camera view.
     * @param promise The promise to resolve the capture result.
     */
    @ReactMethod
    override fun capture(options: ReadableMap?, tag: Double?, promise: Promise) {
        val viewTag = tag?.toInt()
        if (viewTag != null && options != null) {
            val uiManager = UIManagerHelper.getUIManagerForReactTag(reactContext, viewTag)
            reactContext.runOnUiQueueThread {
                val camera = uiManager?.resolveView(viewTag) as CKCamera
                val optionsMap = options.toHashMap()
                    .mapValues { (_, value) ->
                        when (value) {
                            is ReadableMap -> value.toHashMap()
                            is ReadableArray -> value.toArrayList()
                            else -> value
                        }
                    }
                    .mapNotNull { (key, value) ->
                        if (value != null) key to value else null
                    }
                    .toMap()
                camera.capture(optionsMap, promise)
            }
        } else {
            promise.reject("E_CAPTURE_FAILED", "options or/and tag arguments are null, options: $options, tag: $viewTag")
        }
    }

    // Only read and written on the UI thread. Both are posted to the main looper with
    // UiThreadUtil, which keeps working while the React context is torn down.
    private var systemCamera: SystemCamera? = null
    private var invalidated = false

    // React Native calls this off the UI thread, so the cleanup is moved onto it.
    override fun invalidate() {
        UiThreadUtil.runOnUiThread {
            invalidated = true
            systemCamera?.invalidate()
            systemCamera = null
        }
        super.invalidate()
    }

    /**
     * Takes a photo or records a video with the phone's camera app and returns the file.
     *
     * @param options mediaType, cameraType, videoQuality, durationLimit and sizeLimit.
     * @param promise Resolves with the file's uri, name, type, size, width, height and duration.
     */
    @ReactMethod
    override fun launchSystemCamera(options: ReadableMap?, promise: Promise) {
        UiThreadUtil.runOnUiThread {
            if (invalidated) {
                promise.reject("E_CAPTURE_FAILED", "The module was torn down")
                return@runOnUiThread
            }
            val camera = systemCamera ?: SystemCamera(reactContext).also { systemCamera = it }
            camera.launch(options, promise)
        }
    }
}
