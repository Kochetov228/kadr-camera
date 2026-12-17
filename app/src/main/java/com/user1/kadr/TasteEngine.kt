package com.user1.kadr

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext
import kotlin.math.max

/** План съёмки от ИИ: что снимать, какой кадр, какой совет. */
data class AiPlan(
    val subject: String,   // название сюжета, напр. "жёлтая машина у витрины"
    val short: String,     // короткое имя, "машина"
    val coco: String,      // класс COCO для трекера ("car") или "none"
    val crop: TargetBox,   // идеальный кадр (кроп) в координатах кадра скана
    val zoom: Float,       // во сколько раз приблизить (относительно кадра скана)
    val tip: String,       // совет фотографу
    val scanEff: Float     // эффективный зум в момент скана
)

/**
 * "Вкус" — локальная VLM Gemma 4 E2B через LiteRT-LM (скачивается один раз, работает офлайн).
 * Скачивание модели, загрузка движка (GPU, при неудаче CPU) и один запрос по кадру.
 */
class TasteEngine(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var engine: Engine? = null

    var backendName: String = ""
        private set

    val modelFile: File
        get() = File(File(context.filesDir, "models").apply { mkdirs() }, MODEL_NAME)

    fun isModelPresent(): Boolean = try {
        val f = modelFile
        f.exists() && f.length() >= MIN_MODEL_BYTES
    } catch (e: Throwable) {
        false
    }

    fun isReady(): Boolean = engine != null

    /** Загружает движок (блокирующий вызов, звать из IO-потока). */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (engine != null) return true
        val file = modelFile
        if (!file.exists()) return false
        val cacheDir = File(context.filesDir, "models/cache").apply { mkdirs() }
        val attempts = listOf(
            Triple(Backend.GPU(), Backend.GPU(), "GPU"),
            Triple(Backend.CPU(threadCount = 6), Backend.CPU(threadCount = 4), "CPU")
        )
        var lastErr: Throwable? = null
        for ((mainBackend, visionBackend, name) in attempts) {
            try {
                val cfg = EngineConfig(
                    modelPath = file.absolutePath,
                    backend = mainBackend,
                    visionBackend = visionBackend,
                    maxNumTokens = 2048,
                    cacheDir = cacheDir.absolutePath
                )
                val e = Engine(cfg)
                e.initialize()
                engine = e
                backendName = name
                return true
            } catch (t: Throwable) {
                lastErr = t
                engine = null
            }
        }
        throw IOException("Не удалось загрузить модель: ${lastErr?.message ?: lastErr?.javaClass?.simpleName}")
    }

    fun close() {
        try {
            engine?.close()
        } catch (e: Throwable) {
            // ignore
        }
        engine = null
    }

    /** Спрашиваем ИИ про кадр. Вызывать из IO-потока. */
    suspend fun analyze(imagePath: String, scanEff: Float): AiPlan = withContext(Dispatchers.IO) {
        if (engine == null) ensureLoaded()
        val eng = engine ?: throw IOException("модель не загружена")
        val conversation = eng.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(SYSTEM_PROMPT),
                samplerConfig = SamplerConfig(topK = 10, topP = 0.9, temperature = 0.15, seed = 42),
                maxOutputToken = 200
            )
        )
        try {
            val msg = conversation.sendMessage(
                Contents.of(
                    Content.ImageFile(imagePath),
                    Content.Text(USER_PROMPT)
                )
            )
            parsePlan(msg.toString(), scanEff)
        } finally {
            try {
                conversation.close()
            } catch (e: Throwable) {
                // ignore
            }
        }
    }

    /** Скачивает модель с докачкой. onProgress вызывается на главном потоке. */
    suspend fun downloadModel(onProgress: (Float, Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val dest = modelFile
        val part = File(dest.parentFile, MODEL_NAME + ".part")
        dest.parentFile?.mkdirs()
        var existing = if (part.exists()) part.length() else 0L
        var conn = openConnection(MODEL_URL, existing)
        var code = conn.responseCode
        if (existing > 0 && code == 200) {
            // сервер не поддержал докачку — начинаем заново
            conn.disconnect()
            existing = 0L
            if (part.exists()) part.delete()
            conn = openConnection(MODEL_URL, 0L)
            code = conn.responseCode
        }
        if (code != 200 && code != 206) {
            conn.disconnect()
            throw IOException("Сервер ответил HTTP $code")
        }
        val total = if (code == 206) existing + conn.contentLengthLong else conn.contentLengthLong
        try {
            conn.inputStream.use { input ->
                FileOutputStream(part, code == 206 && existing > 0).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var done = existing
                    var lastReport = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 250) {
                            lastReport = now
                            val frac = if (total > 0) done.toFloat() / total.toFloat() else -1f
                            val d = done
                            mainHandler.post { onProgress(frac, d, total) }
                        }
                    }
                    out.flush()
                    val frac = if (total > 0) done.toFloat() / total.toFloat() else -1f
                    mainHandler.post { onProgress(frac, done, total) }
                }
            }
        } finally {
            try {
                conn.disconnect()
            } catch (e: Throwable) {
                // ignore
            }
        }
        if (part.length() < MIN_MODEL_BYTES) {
            throw IOException("Файл скачался не полностью: ${part.length()} байт")
        }
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) throw IOException("Не удалось сохранить файл модели")
        mainHandler.post { onProgress(1f, dest.length(), dest.length()) }
    }

    private fun openConnection(url: String, rangeFrom: Long): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 25000
        c.readTimeout = 40000
        c.setRequestProperty("User-Agent", "kadr-android/1.0")
        if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=$rangeFrom-")
        return c
    }

    private fun parsePlan(raw: String, scanEff: Float): AiPlan {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start >= 0 && end > start) {
            try {
                val o = JSONObject(raw.substring(start, end + 1))
                val subject = o.optString("subject").trim().ifEmpty { "интересный кадр" }.take(60)
                val short = o.optString("short").trim().ifEmpty {
                    subject.split(" ").firstOrNull() ?: "кадр"
                }.take(28)
                val coco = normalizeCoco(o.optString("coco"))
                val tip = o.optString("tip").trim().ifEmpty { "держи ровно и снимай" }.take(90)
                var l = 0.22f
                var t = 0.22f
                var r = 0.78f
                var b = 0.78f
                val arr = o.optJSONArray("crop")
                if (arr != null && arr.length() >= 4) {
                    val x0 = arr.optDouble(0, 0.22).toFloat()
                    val y0 = arr.optDouble(1, 0.22).toFloat()
                    val x1 = arr.optDouble(2, 0.78).toFloat()
                    val y1 = arr.optDouble(3, 0.78).toFloat()
                    val mx = max(max(x0, x1), max(y0, y1))
                    val denom = when {
                        mx > 100f -> 1000f
                        mx > 1.5f -> 100f
                        else -> 1f
                    }
                    l = (minOf(x0, x1) / denom).coerceIn(0f, 1f)
                    t = (minOf(y0, y1) / denom).coerceIn(0f, 1f)
                    r = (maxOf(x0, x1) / denom).coerceIn(0f, 1f)
                    b = (maxOf(y0, y1) / denom).coerceIn(0f, 1f)
                }
                // минимальный размер кропа 18% кадра, сдвигаем внутрь
                if (r - l < 0.18f) {
                    val cx = ((l + r) / 2f).coerceIn(0.09f, 0.91f)
                    l = cx - 0.09f
                    r = cx + 0.09f
                }
                if (b - t < 0.18f) {
                    val cy = ((t + b) / 2f).coerceIn(0.09f, 0.91f)
                    t = cy - 0.09f
                    b = cy + 0.09f
                }
                val w = r - l
                val h = b - t
                val zoom = (1f / max(w, h)).coerceIn(1f, 3.2f)
                return AiPlan(subject, short, coco, TargetBox(short, l, t, r, b), zoom, tip, scanEff)
            } catch (e: Throwable) {
                // упадём в запасной вариант ниже
            }
        }
        return AiPlan(
            "интересный кадр", "кадр", "none",
            TargetBox("кадр", 0.22f, 0.22f, 0.78f, 0.78f),
            1.6f, "держи ровно и снимай", scanEff
        )
    }

    private fun normalizeCoco(raw: String): String {
        val c = raw.trim().lowercase().replace("\"", "").replace(".", "").replace(",", "")
        if (c.isEmpty() || c == "none" || c == "null" || c.contains("нет")) return "none"
        val compact = c.replace(" ", "").replace("_", "")
        return when (compact) {
            "motorbike", "motorbikes" -> "motorcycle"
            "tvmonitor", "television", "monitor" -> "tv"
            "diningtable", "table" -> "dining table"
            "cellphone", "phone", "smartphone" -> "cell phone"
            "pottedplant", "plant", "flower", "flowers" -> "potted plant"
            "sportsball", "ball" -> "sports ball"
            "teddybear" -> "teddy bear"
            "hairdryer" -> "hair drier"
            "wineglass" -> "wine glass"
            "hotdog" -> "hot dog"
            "bicycle", "bike" -> "bicycle"
            "aeroplane", "airplane", "plane" -> "airplane"
            else -> c
        }
    }

    companion object {
        const val MODEL_NAME = "gemma-4-E2B-it.litertlm"
        const val MODEL_URL =
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
        const val MIN_MODEL_BYTES = 2_300_000_000L

        private val SYSTEM_PROMPT = """
Ты — фотограф-наставник в приложении «Кадр». Ты смотришь на кадр с камеры телефона и выбираешь, что в нём стоит снять красиво. Ты не генерируешь картинки, а помогаешь поймать лучший кадр.
Отвечай ТОЛЬКО одним JSON-объектом, без markdown, без пояснений и без текста до или после JSON.
Все текстовые поля — на русском языке (кроме поля coco).
""".trim()

        private val USER_PROMPT = """
Найди в этом кадре самый удачный сюжет для красивого фото. Выбирай не обязательно самый крупный предмет, а то, что красиво по свету, цвету, фону или интересно как история: например, жёлтую машину на фоне заката, а не красную на переднем плане; или чашку в красивом свете.
Верни JSON ровно с такими полями:
{"subject":"название сюжета, 2-5 слов по-русски (например: жёлтая машина у витрины)","short":"одно слово по-русски: машина, кот, чашка, человек, цветок...","coco":"класс объекта из COCO на английском: person, car, cat, dog, bird, cup, bowl, bottle, chair, dining table, tv, laptop, cell phone, book, potted plant, refrigerator, microwave, oven, sink, banana, apple, sandwich, orange, pizza, donut, cake, bicycle, motorcycle, bus, truck, boat, backpack, handbag, suitcase, vase, clock, keyboard, mouse, remote, scissors, teddy bear, sports ball — или none","crop":[x0,y0,x1,y1],"tip":"короткий совет по-русски, 3-7 слов (например: выдели жёлтую машину и приблизь; красивый свет, держи золотой час)"}
Поля crop: прямоугольник ЛУЧШЕГО кадра в долях этого изображения от 0 до 1 (x0,y0 — левый верхний угол, x1,y1 — правый нижний). Он должен плотно обрамлять выбранный сюжет с небольшим запасом: по большей стороне занимать от 35 до 70 процентов кадра.
Поле zoom: во сколько раз приблизить камеру, чтобы crop занял весь кадр (число от 1 до 2.8).
Пример ответа: {"subject":"жёлтая машина у витрины","short":"машина","coco":"car","crop":[0.33,0.30,0.78,0.70],"tip":"выдели жёлтую машину и приблизь"}
""".trim()
    }
}
