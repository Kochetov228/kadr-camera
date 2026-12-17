package com.user1.kadr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.media.Image
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult

/** Найденный объект: координаты нормализованы 0..1 в координатах видоискателя (портрет). */
data class DetBox(
    val label: String,
    val ru: String,
    val score: Float,
    val l: Float,
    val t: Float,
    val r: Float,
    val b: Float
) {
    val cx: Float get() = (l + r) / 2f
    val cy: Float get() = (t + b) / 2f
    val w: Float get() = r - l
    val h: Float get() = b - t
}

/**
 * Детектор объектов на устройстве: MediaPipe ObjectDetector + EfficientDet-Lite0 (int8, COCO 80 классов).
 * На вход — YUV-кадр с камеры, на выход — список DetBox в главный поток.
 */
class VisionEngine(
    private val context: Context,
    private val onResult: (List<DetBox>) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var busy = false

    @Volatile
    private var lastTimestamp = 0L

    @Volatile
    private var lastW = 1

    @Volatile
    private var lastH = 1

    @Volatile
    private var closed = false

    var initError: String? = null
        private set

    private val detector: ObjectDetector? = try {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath("efficientdet_lite0.tflite")
            .setDelegate(Delegate.CPU)
            .build()
        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setScoreThreshold(0.30f)
            .setMaxResults(6)
            .setResultListener { result: ObjectDetectorResult, _ ->
                busy = false
                val boxes = toBoxes(result)
                mainHandler.post { onResult(boxes) }
            }
            .setErrorListener { _: RuntimeException ->
                busy = false
            }
            .build()
        ObjectDetector.createFromOptions(context, options)
    } catch (e: Throwable) {
        initError = e.message ?: e.javaClass.simpleName
        null
    }

    /** Вызывать из фонового потока камеры. Image закрывается внутри. */
    fun analyze(image: Image, rotationDegrees: Int) {
        val det = detector
        if (det == null || closed || busy) {
            try {
                image.close()
            } catch (e: Throwable) {
                // ignore
            }
            return
        }
        busy = true
        var img: Image? = image
        try {
            val bmp = yuv420ToBitmap(image, rotationDegrees)
            image.close()
            img = null
            lastW = bmp.width
            lastH = bmp.height
            val mpImage = BitmapImageBuilder(bmp).build()
            var ts = SystemClock.uptimeMillis()
            if (ts <= lastTimestamp) ts = lastTimestamp + 1
            lastTimestamp = ts
            det.detectAsync(mpImage, ts)
        } catch (e: Throwable) {
            try {
                img?.close()
            } catch (t: Throwable) {
                // ignore
            }
            busy = false
        }
    }

    fun close() {
        closed = true
        try {
            detector?.close()
        } catch (e: Throwable) {
            // ignore
        }
    }

    private fun toBoxes(result: ObjectDetectorResult): List<DetBox> {
        val out = ArrayList<DetBox>()
        val w = lastW.toFloat().coerceAtLeast(1f)
        val h = lastH.toFloat().coerceAtLeast(1f)
        for (d in result.detections()) {
            val rect: RectF = d.boundingBox()
            val cat = d.categories().firstOrNull() ?: continue
            val name = cat.categoryName() ?: continue
            val score = cat.score()
            val l = (rect.left / w).coerceIn(0f, 1f)
            val t = (rect.top / h).coerceIn(0f, 1f)
            val r = (rect.right / w).coerceIn(0f, 1f)
            val b = (rect.bottom / h).coerceIn(0f, 1f)
            if (r - l < 0.02f || b - t < 0.02f) continue
            out.add(DetBox(name, translateLabel(name), score, l, t, r, b))
        }
        return out
    }

    /** YUV_420_888 -> ARGB Bitmap, повёрнутый на rotationDegrees (0/90/180/270). */
    private fun yuv420ToBitmap(image: Image, rotationDegrees: Int): Bitmap {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRow = yPlane.rowStride
        val yPix = yPlane.pixelStride
        val uRow = uPlane.rowStride
        val uPix = uPlane.pixelStride
        val vRow = vPlane.rowStride
        val vPix = vPlane.pixelStride
        val rot = ((rotationDegrees % 360) + 360) % 360
        val swap = rot == 90 || rot == 270
        val outW = if (swap) h else w
        val outH = if (swap) w else h
        val pixels = IntArray(outW * outH)
        for (row in 0 until h) {
            val yRowOff = row * yRow
            val uvRow = row shr 1
            val uvRowOffU = uvRow * uRow
            val uvRowOffV = uvRow * vRow
            for (col in 0 until w) {
                val y = yBuf.get(yRowOff + col * yPix).toInt() and 0xFF
                val uvCol = col shr 1
                val u = (uBuf.get(uvRowOffU + uvCol * uPix).toInt() and 0xFF) - 128
                val v = (vBuf.get(uvRowOffV + uvCol * vPix).toInt() and 0xFF) - 128
                val r = (y + ((1436 * v) shr 10)).coerceIn(0, 255)
                val g = (y - ((352 * u + 731 * v) shr 10)).coerceIn(0, 255)
                val b = (y + ((1815 * u) shr 10)).coerceIn(0, 255)
                val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                when (rot) {
                    90 -> pixels[col * outW + (h - 1 - row)] = argb
                    180 -> pixels[(h - 1 - row) * outW + (w - 1 - col)] = argb
                    270 -> pixels[(w - 1 - col) * outW + row] = argb
                    else -> pixels[row * outW + col] = argb
                }
            }
        }
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, outW, 0, 0, outW, outH)
        return bmp
    }

    companion object {
        private val RU = mapOf(
            "person" to "человек", "car" to "машина", "cat" to "кот", "dog" to "собака",
            "bird" to "птица", "bicycle" to "велосипед", "motorcycle" to "мотоцикл",
            "bus" to "автобус", "truck" to "грузовик", "boat" to "лодка",
            "chair" to "стул", "couch" to "диван", "potted plant" to "растение",
            "bed" to "кровать", "dining table" to "стол", "tv" to "телевизор",
            "laptop" to "ноутбук", "mouse" to "мышь", "keyboard" to "клавиатура",
            "cell phone" to "телефон", "microwave" to "микроволновка", "oven" to "духовка",
            "toaster" to "тостер", "sink" to "раковина", "refrigerator" to "холодильник",
            "book" to "книга", "clock" to "часы", "vase" to "ваза", "cup" to "чашка",
            "fork" to "вилка", "knife" to "нож", "spoon" to "ложка", "bowl" to "миска",
            "bottle" to "бутылка", "wine glass" to "бокал", "banana" to "банан",
            "apple" to "яблоко", "sandwich" to "сэндвич", "orange" to "апельсин",
            "broccoli" to "брокколи", "carrot" to "морковь", "pizza" to "пицца",
            "donut" to "пончик", "cake" to "торт", "backpack" to "рюкзак",
            "umbrella" to "зонт", "handbag" to "сумка", "suitcase" to "чемодан",
            "tie" to "галстук", "sports ball" to "мяч", "skateboard" to "скейт",
            "traffic light" to "светофор", "stop sign" to "знак стоп", "bench" to "скамейка",
            "teddy bear" to "мишка", "hair drier" to "фен", "toothbrush" to "зубная щётка",
            "remote" to "пульт", "scissors" to "ножницы"
        )

        fun translateLabel(l: String): String = RU[l] ?: l
    }
}
