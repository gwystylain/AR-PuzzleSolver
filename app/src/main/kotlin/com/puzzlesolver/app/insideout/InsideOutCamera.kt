package com.puzzlesolver.app.insideout

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import com.puzzlesolver.core.image.RgbImage
import kotlin.math.pow

/**
 * The back camera, for Inside Out's scan alone: every frame upright, as RGB, at an exposure
 * of the scan's choosing.
 *
 * Its own small session rather than the scanning pipeline's. A lobby room has let go of the
 * pipeline's camera ([com.puzzlesolver.app.MainActivity]'s `cameraFree`), nothing here needs
 * a wall, a canvas or a preview surface -- the frames read are the frames shown -- and the
 * bands need an exposure no other room uses. White balance is fixed, at daylight: left to
 * itself it chases a room lit by coloured light, and colour is what is being read.
 *
 * Everything runs on one thread of its own; a frame arriving while the last is being read is
 * dropped by the reader's queue.
 */
class InsideOutCamera(
    context: Context,
    /** The display's rotation in degrees, asked for on every frame. */
    private val displayDegrees: () -> Int,
    private val onFrame: (RgbImage) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("inside-out-camera").apply { start() }
    private val handler = Handler(thread.looper)

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var request: CaptureRequest.Builder? = null
    private var sensorDegrees = 90
    private var manual = false
    private var shutters = Range(1_000_000L, 30_000_000L)
    private var isos = Range(100, 3200)
    private var luma = ByteArray(0)
    private var cb = ByteArray(0)
    private var cr = ByteArray(0)

    @Volatile
    private var closed = false

    /** How much light is let in, as the shutter in nanoseconds times the ISO. */
    private var light = START_LIGHT

    fun start() {
        handler.post {
            try {
                open()
            } catch (e: Exception) {
                fail("The camera would not open (${e.javaClass.simpleName})", e)
            }
        }
    }

    /**
     * Lets in [factor] times the light, within what the camera can do -- and, with no display
     * [inView], not far past where it started: the dark wall between two displays would
     * otherwise open it right up, and the next display come out white. Call from [onFrame].
     */
    fun scaleLight(factor: Double, inView: Boolean) {
        if (!inView && factor > 1 && light >= START_LIGHT * BLIND_LIMIT) return
        if (!manual) return
        val builder = request ?: return
        val before = light
        light = (light * factor).coerceIn(
            shutters.lower.toDouble() * isos.lower,
            SHUTTER.coerceIn(shutters.lower, shutters.upper).toDouble() * isos.upper,
        )
        if (light == before) return
        expose(builder)
        try {
            session?.setRepeatingRequest(builder.build(), null, handler)
        } catch (e: Exception) {
            Log.w(TAG, "exposure not changed", e)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        handler.post {
            try {
                session?.close()
                device?.close()
                reader?.close()
            } catch (e: Exception) {
                Log.w(TAG, "closing", e)
            }
            session = null
            device = null
            reader = null
            thread.quitSafely()
        }
    }

    // The permission is asked for before a scan starts; see MainActivity.
    @SuppressLint("MissingPermission")
    private fun open() {
        if (closed) return
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK
        } ?: return fail("This phone has no back camera")
        val about = manager.getCameraCharacteristics(id)
        sensorDegrees = about.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        manual = about.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
        about.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { shutters = it }
        about.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { isos = it }
        val sizes = about.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        val size = sizes.filter { it.width * 9 == it.height * 16 && it.width <= 1920 }.maxByOrNull { it.width }
            ?: sizes.filter { it.width <= 1920 }.maxByOrNull { it.width * it.height }
            ?: return fail("The camera gives no frames this app can read")
        Log.i(TAG, "camera $id ${size.width}x${size.height} sensor $sensorDegrees manual $manual")
        val frames = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
        reader = frames
        frames.setOnImageAvailableListener({ source ->
            val image = try {
                source.acquireLatestImage()
            } catch (e: IllegalStateException) {
                null
            } ?: return@setOnImageAvailableListener
            val upright = image.use { if (closed) null else upright(it) }
            if (upright != null && !closed) onFrame(upright)
        }, handler)
        manager.openCamera(
            id,
            object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (closed) return camera.close()
                    device = camera
                    try {
                        begin(camera, frames, about)
                    } catch (e: Exception) {
                        fail("The camera would not start (${e.javaClass.simpleName})", e)
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    fail("Another app took the camera")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    fail("The camera stopped (error $error)")
                }
            },
            handler,
        )
    }

    @Suppress("DEPRECATION") // The replacement needs API 28; this app runs from 26.
    private fun begin(camera: CameraDevice, frames: ImageReader, about: CameraCharacteristics) {
        val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(frames.surface)
            set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT)
            val focus = about.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            if (focus?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true) {
                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }
            if (!manual) {
                // The best there is without: metered, and held well down for the light's sake.
                val low = about.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.lower ?: 0
                set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, low / 2)
            }
        }
        if (manual) expose(builder)
        request = builder
        camera.createCaptureSession(
            listOf(frames.surface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (closed) return
                    session = configured
                    try {
                        configured.setRepeatingRequest(builder.build(), null, handler)
                    } catch (e: Exception) {
                        fail("The camera would not start (${e.javaClass.simpleName})", e)
                    }
                }

                override fun onConfigureFailed(configured: CameraCaptureSession) = fail("The camera would not start")
            },
            handler,
        )
    }

    /** [light] as a shutter and an ISO: the shutter as long as [SHUTTER] first, which LEDs that flicker need. */
    private fun expose(builder: CaptureRequest.Builder) {
        val longest = SHUTTER.coerceIn(shutters.lower, shutters.upper)
        val iso = (light / longest).toInt().coerceIn(isos.lower, isos.upper)
        val shutter = (light / iso).toLong().coerceIn(shutters.lower, longest)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutter)
        builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
        builder.set(CaptureRequest.SENSOR_FRAME_DURATION, 33_333_333L)
        Log.i(TAG, "exposure 1/${1_000_000_000L / shutter}s iso $iso")
    }

    /** The frame as the user sees the room: turned upright, BT.601 full range to RGB. */
    private fun upright(image: Image): RgbImage {
        val w = image.width
        val h = image.height
        val (yp, up, vp) = image.planes
        luma = copy(yp, luma)
        cb = copy(up, cb)
        cr = copy(vp, cr)
        val yRow = yp.rowStride
        val yStep = yp.pixelStride
        val cRow = up.rowStride
        val cStep = up.pixelStride
        val turns = ((sensorDegrees - displayDegrees() + 360) % 360) / 90
        val out = if (turns % 2 == 0) RgbImage(w, h) else RgbImage(h, w)
        val data = out.data
        for (y in 0 until h) for (x in 0 until w) {
            val l = luma[y * yRow + x * yStep].toInt() and 0xFF
            val c = (y shr 1) * cRow + (x shr 1) * cStep
            val u = (cb[c].toInt() and 0xFF) - 128
            val v = (cr[c].toInt() and 0xFF) - 128
            val o = 3 * when (turns) {
                1 -> x * h + (h - 1 - y)
                2 -> (h - 1 - y) * w + (w - 1 - x)
                3 -> (w - 1 - x) * h + y
                else -> y * w + x
            }
            data[o] = clamp(l + (359 * v shr 8))
            data[o + 1] = clamp(l - (88 * u + 183 * v shr 8))
            data[o + 2] = clamp(l + (454 * u shr 8))
        }
        return out
    }

    private fun clamp(v: Int): Byte = (if (v < 0) 0 else if (v > 255) 255 else v).toByte()

    private fun copy(plane: Image.Plane, into: ByteArray): ByteArray {
        val buffer = plane.buffer
        val n = buffer.remaining()
        val out = if (into.size >= n) into else ByteArray(n)
        buffer.get(out, 0, n)
        return out
    }

    private fun fail(why: String, e: Exception? = null) {
        Log.w(TAG, why, e)
        if (!closed) onError(why)
    }

    companion object {
        private const val TAG = "InsideOutScan"

        /** The longest shutter: 1/100 s, several flickers of an LED, and short enough to hold still for. */
        private const val SHUTTER = 10_000_000L

        /** 1/100 s at ISO 200. */
        private const val START_LIGHT = 10_000_000.0 * 200
        private const val BLIND_LIMIT = 3.0

        /**
         * How many times the light to let in for the bands, now at [peak] of 255, to come out
         * at a bright but unclipped level; 1 when they are near enough. Pixel values go as
         * about the 2.2th root of light.
         */
        fun lightFactor(peak: Float): Double = when {
            peak in 150f..225f -> 1.0
            // Clipped: how far over cannot be seen, so down in steps.
            peak >= 250f -> 0.5
            else -> (TARGET / peak.coerceAtLeast(20f)).toDouble().pow(2.2).coerceIn(0.4, 4.0)
        }

        private const val TARGET = 195f
    }
}
