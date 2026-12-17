package com.user1.kadr

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.Image
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

private const val DEFAULT_HELPER = "Нажми ✦, чтобы найти кадр"
private val Yellow = Color(0xFFFFD21E)
private val MutedText = Color(0xFFB4B4B8)

/**
 * Вариант зума: физическая камера + цифровой кроп внутри неё.
 * cameraId: "4" — ультравайд 15 мм, "2" — основа 24 мм, "3" — телевик 70 мм, "1" — фронтальная.
 * eff — эффективный зум относительно основной камеры (для подсказок наводчика).
 */
private data class ZoomChoice(
    val label: String,
    val cameraId: String,
    val factor: Float,
    val eff: Float,
    val eqText: String,
    val back: Boolean
)

private val BackChoices = listOf(
    ZoomChoice("0.6x", "4", 1.0f, 0.65f, "15 мм", true),
    ZoomChoice("1x", "2", 1.0f, 1.0f, "24 мм", true),
    ZoomChoice("2x", "2", 2.0f, 2.0f, "24 мм", true),
    ZoomChoice("3x", "3", 1.0f, 2.97f, "70 мм", true),
    ZoomChoice("6x", "3", 2.0f, 6.0f, "70 мм", true),
    ZoomChoice("10x", "3", 3.37f, 10.0f, "70 мм", true)
)

private val FrontChoices = listOf(
    ZoomChoice("1x", "1", 1.0f, 1.0f, "20 мм", false),
    ZoomChoice("2x", "1", 2.0f, 2.0f, "20 мм", false),
    ZoomChoice("4x", "1", 4.0f, 4.0f, "20 мм", false)
)

@Composable
fun CameraScreen(onOpenProbe: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permLauncher.launch(Manifest.permission.CAMERA)
    }

    if (!hasPermission) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Нужен доступ к камере", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                colors = ButtonDefaults.buttonColors(containerColor = Yellow, contentColor = Color.Black),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Разрешить", fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onOpenProbe) {
                Text("Открыть диагностику камер", color = Yellow)
            }
        }
        return
    }

    // --- Состояние ---
    var previewTexture by remember { mutableStateOf<SurfaceTexture?>(null) }
    var choice by remember { mutableStateOf(BackChoices[1]) }
    var opening by remember { mutableStateOf(false) }
    var capturing by remember { mutableStateOf(false) }
    var savedToast by remember { mutableStateOf(false) }
    var infoLine by remember { mutableStateOf<String?>(null) }
    var thumb by remember { mutableStateOf<ImageBitmap?>(null) }
    var lastUri by remember { mutableStateOf<Uri?>(null) }
    var bindError by remember { mutableStateOf<String?>(null) }
    var flashOn by remember { mutableStateOf(false) }

    var mode by remember { mutableStateOf(GuideMode.IDLE) }
    var plan by remember { mutableStateOf<AiPlan?>(null) }
    var isolated by remember { mutableStateOf(false) }
    var countdown by remember { mutableStateOf<Int?>(null) }
    var detections by remember { mutableStateOf<List<DetBox>>(emptyList()) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var autoJob by remember { mutableStateOf<Job?>(null) }

    // Диалог скачивания ИИ-модели
    var modelDialogVisible by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var dlProgress by remember { mutableStateOf(0f) }
    var dlDone by remember { mutableStateOf(0L) }
    var dlTotal by remember { mutableStateOf(0L) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var aiError by remember { mutableStateOf<String?>(null) }

    val engine = remember { Camera2Engine(context) }
    val vision = remember { VisionEngine(context) { boxes -> detections = boxes } }
    val taste = remember { TasteEngine(context) }
    val textureView = remember {
        TextureView(context).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                    previewTexture = st
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                    // ignore
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    previewTexture = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                    // ignore
                }
            }
        }
    }

    val isBack = choice.back
    val choices = if (isBack) BackChoices else FrontChoices

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            try {
                scanJob?.cancel()
                autoJob?.cancel()
                downloadJob?.cancel()
            } catch (e: Throwable) {
                // ignore
            }
            try {
                vision.close()
            } catch (e: Throwable) {
                // ignore
            }
            try {
                taste.close()
            } catch (e: Throwable) {
                // ignore
            }
            engine.shutdown()
        }
    }

    // Кадры для детектора берём только когда идёт наводка
    val frameListener = { img: Image ->
        if (mode == GuideMode.GUIDING || mode == GuideMode.READY) {
            vision.analyze(img, engine.frameRotation)
        } else {
            img.close()
        }
    }
    SideEffect { engine.setFrameListener(frameListener) }

    // Последний снимок для миниатюры галереи
    LaunchedEffect(Unit) {
        val uri = withContext(Dispatchers.IO) { findLatestSaved(context) }
        if (uri != null) {
            lastUri = uri
            thumb = withContext(Dispatchers.IO) { loadThumb(context, uri) }
        }
    }

    // Если ИИ-модель уже скачана — заранее грузим её в фоне
    LaunchedEffect(Unit) {
        if (taste.isModelPresent() && !taste.isReady()) {
            withContext(Dispatchers.IO) {
                try {
                    taste.ensureLoaded()
                } catch (e: Throwable) {
                    // покажем ошибку при скане
                }
            }
        }
    }

    LaunchedEffect(savedToast) {
        if (savedToast) {
            delay(2200)
            savedToast = false
        }
    }
    LaunchedEffect(infoLine) {
        if (infoLine != null) {
            delay(20000)
            infoLine = null
        }
    }

    // Открытие камеры при смене объектива
    LaunchedEffect(previewTexture, choice.cameraId) {
        val st = previewTexture ?: return@LaunchedEffect
        opening = true
        bindError = null
        val ok = engine.open(choice.cameraId, st, choice.factor)
        opening = false
        if (!ok) bindError = engine.lastError ?: "камера не открылась"
    }

    suspend fun doCapture() {
        try {
            val bytes = engine.captureJpeg(flashOn && choice.cameraId == "2")
            val uri = withContext(Dispatchers.IO) { engine.saveJpeg(bytes) }
            if (uri != null) {
                lastUri = uri
                savedToast = true
                val info = withContext(Dispatchers.IO) { readShotInfo(context, uri) }
                val bmp = withContext(Dispatchers.IO) { loadThumb(context, uri) }
                infoLine = info
                if (bmp != null) thumb = bmp
            } else {
                infoLine = "Не удалось сохранить снимок"
            }
        } catch (e: Throwable) {
            infoLine = "Ошибка съёмки: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun resetGuide() {
        scanJob?.cancel()
        scanJob = null
        autoJob?.cancel()
        autoJob = null
        countdown = null
        plan = null
        isolated = false
        mode = GuideMode.IDLE
        detections = emptyList()
    }

    /** Умный скан: локальная VLM выбирает сюжет, кроп, зум и совет. */
    fun startAiScan() {
        if (opening || capturing || mode == GuideMode.SCANNING) return
        infoLine = null
        plan = null
        isolated = false
        detections = emptyList()
        mode = GuideMode.SCANNING
        countdown = 3
        val scanEffAtStart = choice.eff
        scanJob?.cancel()
        scanJob = scope.launch {
            // 1. Кадр текущего видоискателя (портретный, как на экране)
            val frame = textureView.getBitmap(480, 640)
            if (frame == null) {
                countdown = null
                infoLine = "Кадр не готов — попробуй ещё раз"
                mode = GuideMode.IDLE
                return@launch
            }
            val imagePath = File(context.cacheDir, "kadr_scan.jpg").absolutePath
            try {
                withContext(Dispatchers.IO) {
                    FileOutputStream(imagePath).use { out ->
                        frame.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    }
                }
            } catch (e: Throwable) {
                countdown = null
                infoLine = "Не смог сохранить кадр для ИИ"
                mode = GuideMode.IDLE
                return@launch
            }
            // 2. Пока ИИ думает — крутим отсчёт 3-2-1
            val ticker = launch {
                var n = 0
                while (true) {
                    countdown = 3 - (n % 3)
                    n++
                    delay(700)
                }
            }
            try {
                val result = withContext(Dispatchers.IO) {
                    taste.ensureLoaded()
                    taste.analyze(imagePath, scanEffAtStart)
                }
                ticker.cancel()
                countdown = null
                if (mode != GuideMode.SCANNING) return@launch
                plan = result
                isolated = false
                mode = GuideMode.GUIDING
            } catch (e: CancellationException) {
                ticker.cancel()
                countdown = null
                throw e
            } catch (e: Throwable) {
                ticker.cancel()
                countdown = null
                if (mode == GuideMode.SCANNING) {
                    mode = GuideMode.IDLE
                    infoLine = null
                    aiError = e.message ?: e.javaClass.simpleName
                }
            }
        }
    }

    /** Быстрый скан без ИИ (детектор объектов): выбирает самый уверенный/крупный объект. */
    fun startQuickScan() {
        if (opening || capturing) return
        infoLine = null
        plan = null
        isolated = false
        detections = emptyList()
        mode = GuideMode.SCANNING
        countdown = 3
        scanJob?.cancel()
        scanJob = scope.launch {
            for (n in 3 downTo 1) {
                countdown = n
                delay(750)
            }
            countdown = null
            if (mode != GuideMode.SCANNING) return@launch
            val subject = pickSubject(detections)
            if (subject == null) {
                infoLine = "Не нашёл объект — наведи на что-то знакомое и попробуй снова"
                mode = GuideMode.IDLE
                return@launch
            }
            val crop = buildTarget(subject)
            plan = AiPlan(
                subject = subject.ru,
                short = subject.ru,
                coco = subject.label,
                crop = crop,
                zoom = (1f / maxOf(crop.w, crop.h)).coerceAtLeast(1f),
                tip = "найди ${subject.ru} и сними красиво",
                scanEff = choice.eff
            )
            mode = GuideMode.GUIDING
        }
    }

    fun startScan() {
        if (opening || capturing) return
        if (!taste.isModelPresent()) {
            downloadError = null
            modelDialogVisible = true
            return
        }
        startAiScan()
    }

    fun startDownload() {
        if (downloadJob?.isActive == true) return
        downloadError = null
        downloading = true
        dlProgress = 0f
        dlDone = 0L
        dlTotal = 0L
        downloadJob = scope.launch {
            try {
                taste.downloadModel { frac, done, total ->
                    dlProgress = frac
                    dlDone = done
                    dlTotal = total
                }
                downloading = false
                modelDialogVisible = false
                startAiScan()
            } catch (e: CancellationException) {
                downloading = false
                throw e
            } catch (e: Throwable) {
                downloading = false
                downloadError = e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun cancelScan() {
        resetGuide()
    }

    fun selectChoice(c: ZoomChoice) {
        if (opening || capturing) return
        val prev = choice
        choice = c
        if (c.cameraId != prev.cameraId) {
            detections = emptyList()
        } else {
            engine.setZoom(c.factor)
        }
        val p = plan
        if (p != null && (mode == GuideMode.GUIDING || mode == GuideMode.READY)) {
            isolated = c.eff > p.scanEff + 0.03f
        }
    }

    fun manualCapture() {
        if (capturing || opening) return
        if (mode == GuideMode.SCANNING) return
        resetGuide()
        capturing = true
        scope.launch {
            doCapture()
            capturing = false
        }
    }

    // --- Оценка наводки ---
    val p = plan
    val guiding = (mode == GuideMode.GUIDING || mode == GuideMode.READY) && p != null
    val pillsInfo = choices.map { PillInfo(it.label, it.eff) }
    val live: DetBox? = if (guiding && p != null) {
        if (isolated) chooseLive(detections, p.coco, 0.5f, 0.5f)
        else chooseLive(detections, p.coco, p.crop.cx, p.crop.cy)
    } else null
    val guide: GuideEval? = if (guiding && p != null) {
        if (isolated) evaluateAiIsolated(p, pillsInfo, choice.label, live)
        else evaluateAiFrame(p, pillsInfo, choice.label, live)
    } else null
    val readyNow = guide?.ready == true

    // Переходы GUIDING <-> READY и авто-спуск
    LaunchedEffect(mode, readyNow) {
        if (mode == GuideMode.GUIDING && readyNow) {
            mode = GuideMode.READY
        } else if (mode == GuideMode.READY && !readyNow) {
            mode = GuideMode.GUIDING
            autoJob?.cancel()
            autoJob = null
        } else if (mode == GuideMode.READY && readyNow && autoJob == null) {
            autoJob = scope.launch {
                delay(450)
                autoJob = null
                if (mode == GuideMode.READY) {
                    mode = GuideMode.CAPTURING
                    capturing = true
                    doCapture()
                    capturing = false
                    plan = null
                    isolated = false
                    detections = emptyList()
                    countdown = null
                    mode = GuideMode.IDLE
                }
            }
        }
    }

    val helperText = when (mode) {
        GuideMode.SCANNING -> "Ищу кадр…"
        GuideMode.GUIDING -> guide?.tip ?: p?.tip ?: "Наведись на объект"
        GuideMode.READY -> "Готово — держи ровно…"
        GuideMode.CAPTURING -> "Снимаю…"
        GuideMode.IDLE -> infoLine ?: DEFAULT_HELPER
    }
    val hintZoomLabel = if (mode == GuideMode.GUIDING) guide?.zoomHintLabel else null

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Верхняя панель
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AspectIcon()
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("3:4", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("⌄", color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
                }
                Spacer(modifier = Modifier.weight(1f))
                if (choice.cameraId == "2") {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .clickable { flashOn = !flashOn },
                        contentAlignment = Alignment.Center
                    ) {
                        FlashIcon(on = flashOn)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .clickable { onOpenProbe() },
                    contentAlignment = Alignment.Center
                ) {
                    Text("•••", color = Color.White.copy(alpha = 0.9f), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Видоискатель 3:4
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { textureView },
                    modifier = Modifier.fillMaxSize()
                )

                // Сетка и центр-засечки
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val gridColor = Color.White.copy(alpha = 0.28f)
                    val sw = 0.8.dp.toPx()
                    drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), sw)
                    drawLine(gridColor, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), sw)
                    drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), sw)
                    drawLine(gridColor, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), sw)

                    val c = Color.White.copy(alpha = 0.45f)
                    val tick = 9.dp.toPx()
                    val gap = 6.dp.toPx()
                    val cx = w / 2f
                    val cy = h / 2f
                    drawLine(c, Offset(cx - gap - tick, cy), Offset(cx - gap, cy), sw)
                    drawLine(c, Offset(cx + gap, cy), Offset(cx + gap + tick, cy), sw)
                    drawLine(c, Offset(cx, cy - gap - tick), Offset(cx, cy - gap), sw)
                    drawLine(c, Offset(cx, cy + gap), Offset(cx, cy + gap + tick), sw)
                }

                // Оверлей наводчика: отсчёт, рамка/верхняя пилюля, подпись
                GuideOverlay(
                    mode = mode,
                    isolated = isolated,
                    target = plan?.crop,
                    subjectName = plan?.subject,
                    guide = guide,
                    countdown = countdown,
                    modifier = Modifier.fillMaxSize()
                )

                // Отладочный чип: выбранный объектив (только в обычном режиме)
                if (mode == GuideMode.IDLE) {
                    Text(
                        text = "${choice.label} · cam ${choice.cameraId} · ${choice.eqText}" +
                            (if (choice.factor > 1.001f) " (цифра)" else " (оптика)"),
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                if (opening) {
                    Text(
                        text = "Открываю объектив…",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }

                if (bindError != null) {
                    Text(
                        text = "Камера не открылась: $bindError",
                        color = Color(0xFFFF9F0A),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 20.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    )
                }

                // Тост «Сохранено»
                if (savedToast) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 66.dp)
                            .background(Color(0xFF1C1C1E).copy(alpha = 0.92f), RoundedCornerShape(50))
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text("✓ Сохранено в Кадр", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }

                // Пилюли зума + переключение камеры
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .background(Color.Black.copy(alpha = 0.32f), RoundedCornerShape(50))
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    choices.forEach { c ->
                        val selected = c.label == choice.label
                        val hint = hintZoomLabel == c.label
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .then(if (hint) Modifier.border(1.5.dp, Yellow, CircleShape) else Modifier)
                                .clickable { selectChoice(c) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = c.label,
                                color = if (selected || hint) Yellow else Color.White,
                                fontSize = 14.sp,
                                fontWeight = if (selected || hint) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .width(1.dp)
                            .height(20.dp)
                            .background(Color.White.copy(alpha = 0.22f))
                    )
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .clickable {
                                if (opening || capturing) return@clickable
                                resetGuide()
                                if (isBack) {
                                    choice = FrontChoices[0]
                                } else {
                                    choice = BackChoices[1]
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        SwapCameraIcon()
                    }
                }
            }

            // Подсказка под видоискателем
            Text(
                text = helperText,
                color = MutedText,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Center,
                minLines = 2,
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, start = 20.dp, end = 20.dp)
            )

            // Две маленькие иконки (таймер и позы) — пока декоративные
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TimerIcon()
                Spacer(modifier = Modifier.width(26.dp))
                PersonIcon()
            }

            Spacer(modifier = Modifier.weight(1f))

            // Нижний ряд: галерея, затвор, ✦ / ✕
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 30.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Миниатюра последнего снимка
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF17171A))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
                        .clickable {
                            val uri = lastUri
                            if (uri != null) {
                                try {
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "image/*")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(intent)
                                } catch (e: Throwable) {
                                    infoLine = "Нечем открыть галерею"
                                }
                            } else {
                                infoLine = "Снимков пока нет"
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val t = thumb
                    if (t != null) {
                        Image(
                            bitmap = t,
                            contentDescription = "Последний снимок",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        PhotoPlaceholderIcon()
                    }
                }

                // Затвор
                Box(
                    modifier = Modifier
                        .size(78.dp)
                        .clip(CircleShape)
                        .alpha(if (capturing || opening) 0.55f else 1f)
                        .border(3.dp, if (capturing) Yellow else Color.White, CircleShape)
                        .clickable { manualCapture() },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                    )
                }

                // ✦ Скан / ✕ Отмена
                val guideActive = mode == GuideMode.SCANNING || mode == GuideMode.GUIDING || mode == GuideMode.READY
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .alpha(if (mode == GuideMode.CAPTURING) 0.5f else 1f)
                        .background(if (guideActive) Color(0xFF2A2A2E) else Yellow.copy(alpha = 0.16f))
                        .clickable(enabled = mode != GuideMode.CAPTURING) {
                            if (mode == GuideMode.IDLE) startScan() else cancelScan()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (guideActive) {
                        Text("✕", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    } else {
                        SparkleIcon(color = Yellow, size = 26.dp)
                    }
                }
            }
        }

        // Диалог про ИИ-модель
        if (modelDialogVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .pointerInput(Unit) { detectTapGestures { } },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 22.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1C1C1E))
                        .padding(20.dp)
                ) {
                    Text(
                        text = if (downloading) "Скачивание ИИ-модели" else "ИИ-модель для умного скана",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    if (downloading) {
                        val frac = dlProgress
                        if (frac in 0f..1f) {
                            LinearProgressIndicator(
                                progress = { frac.coerceIn(0f, 1f) },
                                color = Yellow,
                                trackColor = Color(0xFF2C2C2E),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                        } else {
                            LinearProgressIndicator(
                                color = Yellow,
                                trackColor = Color(0xFF2C2C2E),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        val pct = if (frac in 0f..1f) "${(frac * 100).toInt()}%" else "…"
                        Text(
                            text = "$pct · ${gb(dlDone)} из ${gb(dlTotal)} ГБ\nМодель Gemma 4 E2B, скачивается один раз.",
                            color = MutedText,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        TextButton(onClick = {
                            downloadJob?.cancel()
                            downloadJob = null
                            downloading = false
                        }) {
                            Text("Отменить скачивание", color = Yellow)
                        }
                    } else {
                        Text(
                            text = "Чтобы камера выбирала красивый кадр и давала советы, как в видео, нужна локальная ИИ-модель Gemma 4 E2B (~2.5 ГБ). Скачивается один раз, потом работает без интернета.",
                            color = MutedText,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        val err = downloadError
                        if (err != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Ошибка: $err", color = Color(0xFFFF9F0A), fontSize = 12.sp, lineHeight = 16.sp)
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Button(
                            onClick = { startDownload() },
                            colors = ButtonDefaults.buttonColors(containerColor = Yellow, contentColor = Color.Black),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (err == null) "Скачать модель (2.5 ГБ)" else "Повторить скачивание", fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        TextButton(
                            onClick = {
                                modelDialogVisible = false
                                startQuickScan()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Быстрый скан без ИИ (детектор)", color = Color.White)
                        }
                        TextButton(
                            onClick = { modelDialogVisible = false },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Отмена", color = MutedText)
                        }
                    }
                }
            }
        }

        // Диалог с полным текстом ошибки ИИ
        val errText = aiError
        if (errText != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.78f))
                    .pointerInput(Unit) { detectTapGestures { } },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 18.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1C1C1E))
                        .padding(18.dp)
                ) {
                    Text("ИИ не запустился", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = errText,
                        color = Color(0xFFE8E8EA),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("kadr ai error", errText))
                                Toast.makeText(context, "Скопировано", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Yellow, contentColor = Color.Black),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Копировать", fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { aiError = null },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C2C2E), contentColor = Color.White),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Закрыть")
                        }
                    }
                }
            }
        }
    }
}

private fun gb(bytes: Long): String {
    if (bytes <= 0L) return "0.00"
    return String.format(Locale.US, "%.2f", bytes / 1073741824.0)
}

private fun parseRational(s: String?): Float? {
    if (s.isNullOrBlank()) return null
    return try {
        if (s.contains("/")) {
            val p = s.split("/")
            p[0].trim().toFloat() / p[1].trim().toFloat()
        } else {
            s.trim().toFloat()
        }
    } catch (e: Throwable) {
        null
    }
}

private fun readShotInfo(context: Context, uri: Uri): String {
    return try {
        context.contentResolver.openInputStream(uri)?.use { ins ->
            val ex = ExifInterface(ins)
            val fl = parseRational(ex.getAttribute(ExifInterface.TAG_FOCAL_LENGTH))
            val fl35 = ex.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.toFloatOrNull()
            val fnum = parseRational(ex.getAttribute(ExifInterface.TAG_F_NUMBER))
                ?: parseRational(ex.getAttribute(ExifInterface.TAG_APERTURE_VALUE))
            val w = ex.getAttribute(ExifInterface.TAG_IMAGE_WIDTH)?.toIntOrNull()
                ?: ex.getAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION)?.toIntOrNull()
            val h = ex.getAttribute(ExifInterface.TAG_IMAGE_LENGTH)?.toIntOrNull()
                ?: ex.getAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION)?.toIntOrNull()
            val parts = ArrayList<String>()
            if (fl != null) parts.add(String.format(Locale.US, "%.1f мм", fl))
            if (fl35 != null) parts.add(String.format(Locale.US, "экв. %.0f мм", fl35))
            if (fnum != null) parts.add(String.format(Locale.US, "f/%.2f", fnum))
            if (w != null && h != null) parts.add("${w}×${h}")
            if (parts.isEmpty()) "Сохранено" else "Снято: " + parts.joinToString(" · ")
        } ?: "Сохранено"
    } catch (e: Throwable) {
        "Сохранено"
    }
}

private fun loadThumb(context: Context, uri: Uri, target: Int = 280): ImageBitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        bmp?.asImageBitmap()
    } catch (e: Throwable) {
        null
    }
}

private fun findLatestSaved(context: Context): Uri? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    return try {
        val cols = arrayOf(MediaStore.Images.Media._ID)
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            cols,
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
            arrayOf("Pictures/Kadr%"),
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { c ->
            if (c.moveToFirst()) {
                ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
            } else {
                null
            }
        }
    } catch (e: Throwable) {
        null
    }
}
