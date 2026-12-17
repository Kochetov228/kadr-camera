package com.user1.kadr

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Диагностика объективов: можно ли из стороннего приложения реально получить телевик / ультравайд.
 * A — прямое открытие физических камер 2/3/4.
 * B — переключение объектива логической камерой 0 при разных zoom ratio (читаем active physical id).
 * C — поток с физической камеры 3 (телевик) внутри сессии логической камеры 0.
 * Ничего в системе не меняет, камеры закрывает.
 */
object LensProbe {

    fun run(context: Context): String {
        val sb = StringBuilder()
        sb.appendLine("ТЕСТ ОБЪЕКТИВОВ")
        sb.appendLine("vivo ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine()
        // дать CameraX время закрыть камеру, если она была открыта
        Thread.sleep(900)

        sb.appendLine("A. Прямое открытие физических камер")
        for (id in listOf("2", "3", "4")) {
            sb.appendLine("  openCamera(\"$id\"): ${tryDirectOpen(context, id)}")
            Thread.sleep(400)
        }
        sb.appendLine()
        sb.appendLine("B. Логическая камера 0: какой объектив активен при зуме")
        sb.appendLine(zoomSwitchTest(context))
        sb.appendLine()
        sb.appendLine("C. Поток с физической камеры 3 (телевик)")
        sb.appendLine(physicalStreamTest(context))
        return sb.toString().trimEnd()
    }

    private fun tryDirectOpen(context: Context, id: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return "нужен Android 9+"
        val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val latch = CountDownLatch(1)
        val res = AtomicReference("нет ответа (таймаут)")
        val cb = object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                res.set("ОТКРЫЛАСЬ")
                camera.close()
                latch.countDown()
            }

            override fun onDisconnected(camera: CameraDevice) {
                res.set("отключена")
                camera.close()
                latch.countDown()
            }

            override fun onError(camera: CameraDevice, error: Int) {
                res.set("ошибка $error (${errorName(error)})")
                camera.close()
                latch.countDown()
            }
        }
        return try {
            mgr.openCamera(id, ContextCompat.getMainExecutor(context), cb)
            latch.await(2, TimeUnit.SECONDS)
            res.get()
        } catch (e: Throwable) {
            "исключение: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun errorName(error: Int): String = when (error) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "занята"
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "лимит камер"
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "камера отключена"
        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "ошибка устройства"
        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "ошибка сервиса"
        else -> "?"
    }

    private fun openLogical(context: Context): Pair<CameraDevice?, String?> {
        val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val latch = CountDownLatch(1)
        val dev = AtomicReference<CameraDevice?>(null)
        val err = AtomicReference<String?>(null)
        val cb = object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                dev.set(camera)
                latch.countDown()
            }

            override fun onDisconnected(camera: CameraDevice) {
                err.set("отключена")
                camera.close()
                latch.countDown()
            }

            override fun onError(camera: CameraDevice, error: Int) {
                err.set("ошибка $error (${errorName(error)})")
                camera.close()
                latch.countDown()
            }
        }
        return try {
            mgr.openCamera("0", ContextCompat.getMainExecutor(context), cb)
            latch.await(3, TimeUnit.SECONDS)
            Pair(dev.get(), err.get() ?: if (dev.get() == null) "таймаут открытия" else null)
        } catch (e: Throwable) {
            Pair(null, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun zoomSwitchTest(context: Context): String {
        val out = StringBuilder()
        val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val (cam, err) = openLogical(context)
        if (cam == null) return "  камера 0 не открылась: $err"
        val handler = Handler(Looper.getMainLooper())
        var reader: ImageReader? = null
        var session: CameraCaptureSession? = null
        try {
            val chars = mgr.getCameraCharacteristics("0")
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
            val size: Size = yuvSizes.minByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(640, 480)
            val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
            reader = r
            r.setOnImageAvailableListener({ rr ->
                try {
                    rr.acquireLatestImage()?.close()
                } catch (e: Throwable) {
                    // ignore
                }
            }, handler)
            val sessLatch = CountDownLatch(1)
            val sessRef = AtomicReference<CameraCaptureSession?>(null)
            val sessErr = AtomicReference<String?>(null)
            val sessCb = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    sessRef.set(s)
                    sessLatch.countDown()
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    sessErr.set("onConfigureFailed")
                    sessLatch.countDown()
                }
            }
            cam.createCaptureSession(listOf(r.surface), sessCb, handler)
            sessLatch.await(4, TimeUnit.SECONDS)
            val s = sessRef.get()
            if (s == null) return "  не удалось создать сессию: ${sessErr.get() ?: "таймаут"}"
            session = s

            val ratios = listOf(0.67f, 0.8f, 1.0f, 1.5f, 2.0f, 2.5f, 2.8f, 2.95f, 3.0f, 3.1f, 4.0f, 6.0f, 10.0f)
            out.appendLine("  (2 = основная 23.6мм, 3 = телевик 70.2мм, 4 = ультравайд 15.4мм)")
            for (ratio in ratios) {
                val latch = CountDownLatch(1)
                val activeId = AtomicReference<String?>(null)
                val resultZoom = AtomicReference<Float?>(null)
                val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(r.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio)
                }.build()
                val cb = object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        activeId.set(result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID))
                        resultZoom.set(result.get(CaptureResult.CONTROL_ZOOM_RATIO))
                        latch.countDown()
                    }
                }
                s.setRepeatingRequest(req, cb, handler)
                latch.await(2, TimeUnit.SECONDS)
                out.appendLine(
                    "  zoom " + String.format(Locale.US, "%.2f", ratio) +
                        " → активная камера: " + (activeId.get() ?: "нет данных") +
                        ", zoom в кадре: " + (resultZoom.get()?.let { String.format(Locale.US, "%.2f", it) } ?: "?")
                )
                Thread.sleep(140)
            }
        } catch (e: Throwable) {
            out.appendLine("  Ошибка: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try { session?.close() } catch (e: Throwable) {}
            try { reader?.close() } catch (e: Throwable) {}
            try { cam.close() } catch (e: Throwable) {}
        }
        return out.toString().trimEnd()
    }

    private fun physicalStreamTest(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return "  нужен Android 9+"
        val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val (cam, err) = openLogical(context)
        if (cam == null) return "  камера 0 не открылась: $err"
        val handler = Handler(Looper.getMainLooper())
        val mainExec = ContextCompat.getMainExecutor(context)
        var jpegReader: ImageReader? = null
        var logicalReader: ImageReader? = null
        var session: CameraCaptureSession? = null
        try {
            val physChars = mgr.getCameraCharacteristics("3")
            val physMap = physChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSizes = physMap?.getOutputSizes(ImageFormat.JPEG) ?: emptyArray()
            val size: Size = jpegSizes
                .filter { it.width.toLong() * it.height <= 4096L * 3072L }
                .maxByOrNull { it.width.toLong() * it.height.toLong() }
                ?: Size(1280, 960)

            val logicalChars = mgr.getCameraCharacteristics("0")
            val logicalMap = logicalChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSizes = logicalMap?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
            val small: Size = yuvSizes.minByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(640, 480)

            val jr = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
            jpegReader = jr
            val lr = ImageReader.newInstance(small.width, small.height, ImageFormat.YUV_420_888, 2)
            logicalReader = lr

            val jpegBytes = AtomicReference<ByteArray?>(null)
            val imgLatch = CountDownLatch(1)
            jr.setOnImageAvailableListener({ r ->
                try {
                    val img = r.acquireLatestImage()
                    if (img != null) {
                        try {
                            val buf = img.planes[0].buffer
                            val bytes = ByteArray(buf.remaining())
                            buf.get(bytes)
                            jpegBytes.set(bytes)
                            imgLatch.countDown()
                        } finally {
                            img.close()
                        }
                    }
                } catch (e: Throwable) {
                    // ignore
                }
            }, handler)

            val configs = listOf(
                OutputConfiguration(lr.surface),
                OutputConfiguration(jr.surface).apply { setPhysicalCameraId("3") }
            )
            val sessLatch = CountDownLatch(1)
            val sessRef = AtomicReference<CameraCaptureSession?>(null)
            val sessErr = AtomicReference<String?>(null)
            val sessCb = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    sessRef.set(s)
                    sessLatch.countDown()
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    sessErr.set("HAL отклонил конфигурацию (onConfigureFailed)")
                    sessLatch.countDown()
                }
            }
            try {
                val sc = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, configs, mainExec, sessCb)
                cam.createCaptureSession(sc)
            } catch (e: Throwable) {
                sessErr.set("${e.javaClass.simpleName}: ${e.message}")
                sessLatch.countDown()
            }
            sessLatch.await(4, TimeUnit.SECONDS)
            val s = sessRef.get()
            if (s == null) return "  не удалось: ${sessErr.get() ?: "таймаут"}"
            session = s

            val capLatch = CountDownLatch(1)
            val capErr = AtomicReference<String?>(null)
            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(jr.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }.build()
            val cb = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    capLatch.countDown()
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    capErr.set("CaptureFailed reason=${failure.reason}; wasImageCaptured=${failure.wasImageCaptured()}")
                    capLatch.countDown()
                }
            }
            try {
                s.capture(req, cb, handler)
            } catch (e: Throwable) {
                capErr.set("${e.javaClass.simpleName}: ${e.message}")
                capLatch.countDown()
            }
            capLatch.await(4, TimeUnit.SECONDS)
            imgLatch.await(3, TimeUnit.SECONDS)
            val bytes = jpegBytes.get()
            if (bytes == null || bytes.isEmpty()) {
                return "  кадр не получен (${capErr.get() ?: "таймаут"})"
            }
            val saved = saveJpeg(context, bytes, "KADR_TEST_TELE")
            return "  УСПЕХ: получен JPEG с физ. камеры 3 (${size.width}x${size.height}, ${bytes.size / 1024} КБ)\n  сохранён: $saved"
        } catch (e: Throwable) {
            return "  Ошибка: ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            try { session?.close() } catch (e: Throwable) {}
            try { jpegReader?.close() } catch (e: Throwable) {}
            try { logicalReader?.close() } catch (e: Throwable) {}
            try { cam.close() } catch (e: Throwable) {}
        }
    }

    private fun saveJpeg(context: Context, bytes: ByteArray, prefix: String): String {
        val name = prefix + "_" + SimpleDateFormat("HHmmss", Locale.US).format(Date()) + ".jpg"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Kadr")
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    "Pictures/Kadr/$name"
                } else {
                    "не удалось вставить в MediaStore"
                }
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Kadr").apply { mkdirs() }
                val f = File(dir, name)
                f.writeBytes(bytes)
                f.absolutePath
            }
        } catch (e: Throwable) {
            "ошибка сохранения: ${e.message}"
        }
    }
}
