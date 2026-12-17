package com.user1.kadr

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Камера на чистом Camera2 с прямым доступом к физическим камерам vivo:
 *   "4" — ультравайд (15.4 мм), "2" — основная (23.6 мм), "3" — телевик (70.2 мм), "1" — фронтальная.
 * Цифровой зум внутри объектива — через SCALER_CROP_REGION (превью и снимок зумятся одинаково).
 */
class Camera2Engine(private val context: Context) {

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("kadr-camera").apply { start() }
    private val handler = Handler(thread.looper)

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var jpegReader: ImageReader? = null

    private var activeArray: Rect = Rect(0, 0, 4000, 3000)
    private var zoomFactor: Float = 1f
    private var sensorOrientation = 90
    private var facing = CameraCharacteristics.LENS_FACING_BACK
    private var jpegSize = Size(4000, 3000)
    private var hasFlash = false
    private var afMode = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
    private var oisSupported = false

    @Volatile
    var lastError: String? = null

    suspend fun open(cameraId: String, st: SurfaceTexture, factor: Float): Boolean {
        closeDevice()
        try {
            val chars = manager.getCameraCharacteristics(cameraId)
            facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_BACK
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                ?: Rect(0, 0, 4000, 3000)
            hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?: IntArray(0)
            oisSupported = oisModes.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
            val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
            afMode = when {
                afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) ->
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                afModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) ->
                    CaptureRequest.CONTROL_AF_MODE_AUTO
                else -> CaptureRequest.CONTROL_AF_MODE_OFF
            }

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: throw IOException("нет карты потоков")
            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)?.toList() ?: emptyList()
            jpegSize = jpegSizes
                .filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.02f }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: jpegSizes.maxByOrNull { it.width.toLong() * it.height }
                ?: Size(1920, 1440)
            val previewSizes = try {
                map.getOutputSizes(SurfaceTexture::class.java)?.toList()
            } catch (e: Throwable) {
                null
            } ?: emptyList()
            val previewSize = previewSizes
                .filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.02f && it.width <= 1920 }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: previewSizes.firstOrNull()
                ?: Size(1280, 960)

            st.setDefaultBufferSize(previewSize.width, previewSize.height)
            val pSurface = Surface(st)
            previewSurface = pSurface
            val reader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)
            jpegReader = reader

            val dev = withTimeout(4000) { openDevice(cameraId) }
            device = dev
            val sess = withTimeout(5000) {
                createSession(dev, listOf(pSurface, reader.surface))
            }
            session = sess

            zoomFactor = factor.coerceAtLeast(1f)
            val builder = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(pSurface)
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            if (oisSupported) {
                builder.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }
            builder.set(CaptureRequest.SCALER_CROP_REGION, cropRectFor(zoomFactor))
            previewBuilder = builder
            sess.setRepeatingRequest(builder.build(), null, handler)
            lastError = null
            return true
        } catch (e: Throwable) {
            lastError = e.message ?: e.javaClass.simpleName
            closeDevice()
            return false
        }
    }

    fun setZoom(factor: Float) {
        zoomFactor = factor.coerceAtLeast(1f)
        val b = previewBuilder ?: return
        val s = session ?: return
        try {
            b.set(CaptureRequest.SCALER_CROP_REGION, cropRectFor(zoomFactor))
            s.setRepeatingRequest(b.build(), null, handler)
        } catch (e: Throwable) {
            lastError = e.message
        }
    }

    suspend fun captureJpeg(flash: Boolean): ByteArray {
        // Для вспышки сначала обязательно прогоняем precapture (замер экспозиции со вспышкой),
        // иначе кадр получается тёмным: AE считает, что вспышка сработает, а её нет.
        var useFlash = flash && hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
        if (useFlash) {
            useFlash = runPrecapture()
        }
        try {
            return withTimeout(8000) { doCapture(useFlash) }
        } finally {
            if (useFlash) restorePreview()
        }
    }

    private suspend fun doCapture(useFlash: Boolean): ByteArray {
        val dev = device ?: throw IOException("камера не открыта")
        val sess = session ?: throw IOException("сессия не готова")
        val reader = jpegReader ?: throw IOException("нет приёмника кадров")
        return suspendCancellableCoroutine<ByteArray> { cont ->
            reader.setOnImageAvailableListener({ r ->
                try {
                    val img = r.acquireNextImage()
                    if (img != null) {
                        try {
                            val buf = img.planes[0].buffer
                            val bytes = ByteArray(buf.remaining())
                            buf.get(bytes)
                            if (cont.isActive) cont.resume(bytes)
                        } finally {
                            img.close()
                        }
                    }
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }, handler)

            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            req.addTarget(reader.surface)
            req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            req.set(CaptureRequest.CONTROL_AF_MODE, afMode)
            req.set(
                CaptureRequest.CONTROL_AE_MODE,
                if (useFlash) CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                else CaptureRequest.CONTROL_AE_MODE_ON
            )
            if (oisSupported) {
                req.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }
            req.set(CaptureRequest.SCALER_CROP_REGION, cropRectFor(zoomFactor))
            req.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
            req.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            val cb = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    if (cont.isActive) {
                        cont.resumeWithException(IOException("снимок не удался (код ${failure.reason})"))
                    }
                }
            }
            try {
                sess.capture(req.build(), cb, handler)
            } catch (e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    fun saveJpeg(bytes: ByteArray): Uri? {
        val name = "KADR_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "$name.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Kadr")
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                }
                uri
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Kadr").apply { mkdirs() }
                val f = File(dir, "$name.jpg")
                f.writeBytes(bytes)
                Uri.fromFile(f)
            }
        } catch (e: Throwable) {
            lastError = e.message
            null
        }
    }

    fun closeDevice() {
        try {
            session?.close()
        } catch (e: Throwable) {
            // ignore
        }
        session = null
        try {
            device?.close()
        } catch (e: Throwable) {
            // ignore
        }
        device = null
        try {
            jpegReader?.close()
        } catch (e: Throwable) {
            // ignore
        }
        jpegReader = null
        try {
            previewSurface?.release()
        } catch (e: Throwable) {
            // ignore
        }
        previewSurface = null
        previewBuilder = null
    }

    fun shutdown() {
        closeDevice()
        try {
            thread.quitSafely()
        } catch (e: Throwable) {
            // ignore
        }
    }

    private fun cropRectFor(factor: Float): Rect {
        val f = factor.coerceAtLeast(1f)
        val w = activeArray.width()
        val h = activeArray.height()
        val cw = (w / f).roundToInt().coerceIn(16, w)
        val ch = (h / f).roundToInt().coerceIn(16, h)
        // сохраняем соотношение сторон 4:3 у кропа
        val cw2 = min(cw, (ch * 4f / 3f).roundToInt())
        val ch2 = (cw2 * 3f / 4f).roundToInt()
        val left = activeArray.left + (w - cw2) / 2
        val top = activeArray.top + (h - ch2) / 2
        return Rect(left, top, left + cw2, top + ch2)
    }

    /**
     * Precapture-последовательность перед снимком со вспышкой:
     * шлём триггер START и ждём, пока AE перейдёт в состояние, готовое к вспышке.
     * Возвращает true, если вспышка готова; при таймауте/ошибке — false (снимаем без неё, чтобы не было темноты).
     */
    private suspend fun runPrecapture(): Boolean {
        val dev = device ?: return false
        val sess = session ?: return false
        val pSurface = previewSurface ?: return false
        val preBuilder = try {
            dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(pSurface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, afMode)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                if (oisSupported) {
                    set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                    )
                }
                set(CaptureRequest.SCALER_CROP_REGION, cropRectFor(zoomFactor))
                set(
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START
                )
            }
        } catch (e: Throwable) {
            return false
        }

        val ready = withTimeoutOrNull(2500) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val cb = object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                        if (aeState == null ||
                            aeState == CaptureResult.CONTROL_AE_STATE_PRECONVERGED ||
                            aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                            aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED
                        ) {
                            if (cont.isActive) cont.resume(true)
                        }
                    }

                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: CaptureFailure
                    ) {
                        if (cont.isActive) cont.resume(false)
                    }
                }
                try {
                    sess.setRepeatingRequest(preBuilder.build(), cb, handler)
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false

        // Убираем триггер, оставляя режим вспышки для самого кадра.
        try {
            preBuilder.set(
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
            )
            sess.setRepeatingRequest(preBuilder.build(), null, handler)
        } catch (e: Throwable) {
            // ignore
        }
        return ready
    }

    private fun restorePreview() {
        val pb = previewBuilder ?: return
        val sess = session ?: return
        try {
            sess.setRepeatingRequest(pb.build(), null, handler)
        } catch (e: Throwable) {
            // ignore
        }
    }

    private fun jpegOrientation(): Int {
        // Для задней камеры (сенсор 90°) и фронтальной (270°) в портретной ориентации
        // нужный поворот JPEG совпадает с SENSOR_ORIENTATION.
        return sensorOrientation
    }

    @Suppress("DEPRECATION")
    private suspend fun openDevice(cameraId: String): CameraDevice =
        suspendCancellableCoroutine { cont ->
            try {
                manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (cont.isActive) cont.resume(camera) else camera.close()
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (cont.isActive) cont.resumeWithException(IOException("камера отключилась"))
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (cont.isActive) cont.resumeWithException(IOException("камера не открылась (ошибка $error)"))
                    }
                }, handler)
            } catch (e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }

    @Suppress("DEPRECATION")
    private suspend fun createSession(dev: CameraDevice, surfaces: List<Surface>): CameraCaptureSession =
        suspendCancellableCoroutine { cont ->
            try {
                dev.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cont.isActive) cont.resume(session) else session.close()
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (cont.isActive) cont.resumeWithException(IOException("сессия камеры не сконфигурировалась"))
                    }
                }, handler)
            } catch (e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
}
