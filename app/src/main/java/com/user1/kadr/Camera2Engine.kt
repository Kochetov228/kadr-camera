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
import android.media.Image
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
 * РљР°РјРµСЂР° РЅР° С‡РёСЃС‚РѕРј Camera2 СЃ РїСЂСЏРјС‹Рј РґРѕСЃС‚СѓРїРѕРј Рє С„РёР·РёС‡РµСЃРєРёРј РєР°РјРµСЂР°Рј vivo:
 *   "4" вЂ” СѓР»СЊС‚СЂР°РІР°Р№Рґ (15.4 РјРј), "2" вЂ” РѕСЃРЅРѕРІРЅР°СЏ (23.6 РјРј), "3" вЂ” С‚РµР»РµРІРёРє (70.2 РјРј), "1" вЂ” С„СЂРѕРЅС‚Р°Р»СЊРЅР°СЏ.
 * Р¦РёС„СЂРѕРІРѕР№ Р·СѓРј РІРЅСѓС‚СЂРё РѕР±СЉРµРєС‚РёРІР° вЂ” С‡РµСЂРµР· SCALER_CROP_REGION (РїСЂРµРІСЊСЋ Рё СЃРЅРёРјРѕРє Р·СѓРјСЏС‚СЃСЏ РѕРґРёРЅР°РєРѕРІРѕ).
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
    private var analysisReader: ImageReader? = null
    private var analysisSurface: Surface? = null

    @Volatile
    private var frameListener: ((Image) -> Unit)? = null

    /** На сколько градусов нужно повернуть кадр анализа (совпадает с JPEG-ориентацией). */
    val frameRotation: Int
        get() = sensorOrientation

    /** Слушатель кадров анализа (YUV). Вызывается на фоновом потоке камеры; обязан закрыть Image. */
    fun setFrameListener(l: ((Image) -> Unit)?) {
        frameListener = l
    }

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
                ?: throw IOException("РЅРµС‚ РєР°СЂС‚С‹ РїРѕС‚РѕРєРѕРІ")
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

            // Поток для анализа (детектор объектов): небольшой YUV 4:3
            val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList() ?: emptyList()
            val aCands = yuvSizes.filter {
                abs(it.width.toFloat() / it.height - 4f / 3f) < 0.02f && it.width >= 640
            }
            val analysisSize = aCands.minByOrNull { it.width.toLong() * it.height }
                ?: yuvSizes.maxByOrNull { it.width.toLong() * it.height }
                ?: Size(640, 480)
            val aReader = ImageReader.newInstance(analysisSize.width, analysisSize.height, ImageFormat.YUV_420_888, 2)
            analysisReader = aReader
            val aSurface = aReader.surface
            analysisSurface = aSurface
            aReader.setOnImageAvailableListener({ r ->
                try {
                    val img = r.acquireLatestImage()
                    if (img != null) {
                        val l = frameListener
                        if (l != null) l(img) else img.close()
                    }
                } catch (e: Throwable) {
                    // ignore
                }
            }, handler)

            val dev = withTimeout(4000) { openDevice(cameraId) }
            device = dev
            val sess = withTimeout(5000) {
                createSession(dev, listOf(pSurface, reader.surface, aSurface))
            }
            session = sess

            zoomFactor = factor.coerceAtLeast(1f)
            val builder = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(pSurface)
            builder.addTarget(aSurface)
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
        // Р”Р»СЏ РІСЃРїС‹С€РєРё СЃРЅР°С‡Р°Р»Р° РѕР±СЏР·Р°С‚РµР»СЊРЅРѕ РїСЂРѕРіРѕРЅСЏРµРј precapture (Р·Р°РјРµСЂ СЌРєСЃРїРѕР·РёС†РёРё СЃРѕ РІСЃРїС‹С€РєРѕР№),
        // РёРЅР°С‡Рµ РєР°РґСЂ РїРѕР»СѓС‡Р°РµС‚СЃСЏ С‚С‘РјРЅС‹Рј: AE СЃС‡РёС‚Р°РµС‚, С‡С‚Рѕ РІСЃРїС‹С€РєР° СЃСЂР°Р±РѕС‚Р°РµС‚, Р° РµС‘ РЅРµС‚.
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
        val dev = device ?: throw IOException("РєР°РјРµСЂР° РЅРµ РѕС‚РєСЂС‹С‚Р°")
        val sess = session ?: throw IOException("СЃРµСЃСЃРёСЏ РЅРµ РіРѕС‚РѕРІР°")
        val reader = jpegReader ?: throw IOException("РЅРµС‚ РїСЂРёС‘РјРЅРёРєР° РєР°РґСЂРѕРІ")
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
                        cont.resumeWithException(IOException("СЃРЅРёРјРѕРє РЅРµ СѓРґР°Р»СЃСЏ (РєРѕРґ ${failure.reason})"))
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
            analysisReader?.close()
        } catch (e: Throwable) {
            // ignore
        }
        analysisReader = null
        analysisSurface = null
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
        // СЃРѕС…СЂР°РЅСЏРµРј СЃРѕРѕС‚РЅРѕС€РµРЅРёРµ СЃС‚РѕСЂРѕРЅ 4:3 Сѓ РєСЂРѕРїР°
        val cw2 = min(cw, (ch * 4f / 3f).roundToInt())
        val ch2 = (cw2 * 3f / 4f).roundToInt()
        val left = activeArray.left + (w - cw2) / 2
        val top = activeArray.top + (h - ch2) / 2
        return Rect(left, top, left + cw2, top + ch2)
    }

    /**
     * Precapture-РїРѕСЃР»РµРґРѕРІР°С‚РµР»СЊРЅРѕСЃС‚СЊ РїРµСЂРµРґ СЃРЅРёРјРєРѕРј СЃРѕ РІСЃРїС‹С€РєРѕР№:
     * С€Р»С‘Рј С‚СЂРёРіРіРµСЂ START Рё Р¶РґС‘Рј, РїРѕРєР° AE РїРµСЂРµР№РґС‘С‚ РІ СЃРѕСЃС‚РѕСЏРЅРёРµ, РіРѕС‚РѕРІРѕРµ Рє РІСЃРїС‹С€РєРµ.
     * Р’РѕР·РІСЂР°С‰Р°РµС‚ true, РµСЃР»Рё РІСЃРїС‹С€РєР° РіРѕС‚РѕРІР°; РїСЂРё С‚Р°Р№РјР°СѓС‚Рµ/РѕС€РёР±РєРµ вЂ” false (СЃРЅРёРјР°РµРј Р±РµР· РЅРµС‘, С‡С‚РѕР±С‹ РЅРµ Р±С‹Р»Рѕ С‚РµРјРЅРѕС‚С‹).
     */
    private suspend fun runPrecapture(): Boolean {
        val dev = device ?: return false
        val sess = session ?: return false
        val pSurface = previewSurface ?: return false
        val preBuilder = try {
            dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(pSurface)
                analysisSurface?.let { if (it.isValid) addTarget(it) }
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
                            aeState == CaptureResult.CONTROL_AE_STATE_PRECAPTURE ||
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

        // РЈР±РёСЂР°РµРј С‚СЂРёРіРіРµСЂ, РѕСЃС‚Р°РІР»СЏСЏ СЂРµР¶РёРј РІСЃРїС‹С€РєРё РґР»СЏ СЃР°РјРѕРіРѕ РєР°РґСЂР°.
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
        // Р”Р»СЏ Р·Р°РґРЅРµР№ РєР°РјРµСЂС‹ (СЃРµРЅСЃРѕСЂ 90В°) Рё С„СЂРѕРЅС‚Р°Р»СЊРЅРѕР№ (270В°) РІ РїРѕСЂС‚СЂРµС‚РЅРѕР№ РѕСЂРёРµРЅС‚Р°С†РёРё
        // РЅСѓР¶РЅС‹Р№ РїРѕРІРѕСЂРѕС‚ JPEG СЃРѕРІРїР°РґР°РµС‚ СЃ SENSOR_ORIENTATION.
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
                        if (cont.isActive) cont.resumeWithException(IOException("РєР°РјРµСЂР° РѕС‚РєР»СЋС‡РёР»Р°СЃСЊ"))
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (cont.isActive) cont.resumeWithException(IOException("РєР°РјРµСЂР° РЅРµ РѕС‚РєСЂС‹Р»Р°СЃСЊ (РѕС€РёР±РєР° $error)"))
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
                        if (cont.isActive) cont.resumeWithException(IOException("СЃРµСЃСЃРёСЏ РєР°РјРµСЂС‹ РЅРµ СЃРєРѕРЅС„РёРіСѓСЂРёСЂРѕРІР°Р»Р°СЃСЊ"))
                    }
                }, handler)
            } catch (e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
}
