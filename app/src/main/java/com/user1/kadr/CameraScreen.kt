package com.user1.kadr

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

private const val DEFAULT_HELPER = "Нажми ✦, чтобы найти кадр"
private val Yellow = Color(0xFFFFD21E)
private val MutedText = Color(0xFFB4B4B8)

private data class ZoomInfo(val ratio: Float = 1f, val min: Float = 1f, val max: Float = 10f)

private data class ZoomPill(val label: String, val ratio: Float)

@Composable
fun CameraScreen(onOpenProbe: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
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
                Text("Открыть пробник камеры", color = Yellow)
            }
        }
        return
    }

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var zoom by remember { mutableStateOf(ZoomInfo()) }
    var flashOn by remember { mutableStateOf(false) }
    var capturing by remember { mutableStateOf(false) }
    var savedToast by remember { mutableStateOf(false) }
    var infoLine by remember { mutableStateOf<String?>(null) }
    var lensTestText by remember { mutableStateOf<String?>(null) }
    var lensTestDone by remember { mutableStateOf(false) }
    var thumb by remember { mutableStateOf<ImageBitmap?>(null) }
    var lastUri by remember { mutableStateOf<Uri?>(null) }
    var bindError by remember { mutableStateOf<String?>(null) }

    val isBack = lensFacing == CameraSelector.LENS_FACING_BACK

    // 1. Пробуем открыть скрытые физические камеры (до привязки CameraX).
    LaunchedEffect(Unit) {
        lensTestText = withContext(Dispatchers.IO) {
            try {
                DirectCameraTest.run(context, listOf("2", "3", "4"))
            } catch (e: Throwable) {
                ""
            }
        }
        lensTestDone = true
    }

    // 2. Последний снимок для миниатюры галереи.
    LaunchedEffect(Unit) {
        val uri = withContext(Dispatchers.IO) { findLatestSaved(context) }
        if (uri != null) {
            lastUri = uri
            thumb = withContext(Dispatchers.IO) { loadThumb(context, uri) }
        }
    }

    // 3. Автоскрытие подсказок.
    LaunchedEffect(savedToast) {
        if (savedToast) {
            delay(2200)
            savedToast = false
        }
    }
    LaunchedEffect(infoLine) {
        if (infoLine != null) {
            delay(7000)
            infoLine = null
        }
    }
    LaunchedEffect(lensTestText) {
        if (!lensTestText.isNullOrEmpty()) {
            delay(10000)
            lensTestText = null
        }
    }

    // 4. Привязка камеры.
    LaunchedEffect(previewView, lensFacing, lensTestDone) {
        val pv = previewView
        if (!lensTestDone) return@LaunchedEffect
        bindError = null
        try {
            val executor = ContextCompat.getMainExecutor(context)
            val provider = ProcessCameraProvider.getInstance(context).awaitResult(executor)
            val preview = Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .build()
            preview.setSurfaceProvider(pv.surfaceProvider)
            val ic = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .build()
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            provider.unbindAll()
            val cam = provider.bindToLifecycle(lifecycleOwner, selector, preview, ic)
            camera = cam
            imageCapture = ic
        } catch (e: Throwable) {
            bindError = e.message ?: e.javaClass.simpleName
            camera = null
            imageCapture = null
        }
    }

    // 5. Наблюдаем за зумом.
    DisposableEffect(camera) {
        val cam = camera
        val observer = Observer<ZoomState> { z ->
            zoom = ZoomInfo(z.zoomRatio, z.minZoomRatio, z.maxZoomRatio)
        }
        cam?.cameraInfo?.zoomState?.observeForever(observer)
        cam?.cameraInfo?.zoomState?.value?.let { z ->
            zoom = ZoomInfo(z.zoomRatio, z.minZoomRatio, z.maxZoomRatio)
        }
        onDispose {
            cam?.cameraInfo?.zoomState?.removeObserver(observer)
        }
    }

    fun setZoom(ratio: Float) {
        val cam = camera ?: return
        val target = ratio.coerceIn(zoom.min, zoom.max)
        cam.cameraControl.setZoomRatio(target)
    }

    fun takePhoto() {
        val ic = imageCapture ?: return
        if (capturing) return
        capturing = true
        val back = lensFacing == CameraSelector.LENS_FACING_BACK
        ic.flashMode = if (flashOn && back) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        val name = "KADR_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val options: ImageCapture.OutputFileOptions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$name.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Kadr")
            }
            ImageCapture.OutputFileOptions.Builder(
                context.contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                cv
            ).build()
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Kadr").apply { mkdirs() }
            ImageCapture.OutputFileOptions.Builder(File(dir, "$name.jpg")).build()
        }
        ic.takePicture(
            options,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    capturing = false
                    savedToast = true
                    scope.launch {
                        val uri = outputFileResults.savedUri
                            ?: withContext(Dispatchers.IO) { findLatestSaved(context) }
                        if (uri != null) {
                            lastUri = uri
                            val info = withContext(Dispatchers.IO) { readShotInfo(context, uri) }
                            val bmp = withContext(Dispatchers.IO) { loadThumb(context, uri) }
                            infoLine = info
                            if (bmp != null) thumb = bmp
                        } else {
                            infoLine = "Сохранено"
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    capturing = false
                    infoLine = "Ошибка съёмки: ${exception.message}"
                }
            }
        )
    }

    // Пилюли зума: для задней камеры 0.7x / 1x / 2x / 3x / 10x, для фронтальной попроще.
    val pills: List<ZoomPill> = remember(zoom.min, zoom.max, isBack) {
        val raw = if (isBack) {
            listOf(zoom.min, 1f, 2f, 3f, 10f)
        } else {
            listOf(1f, 2f, 4f)
        }
        raw.map { r -> r.coerceIn(zoom.min, zoom.max) }
            .distinctBy { (it * 100).toInt() }
            .map { r -> ZoomPill(pillLabel(r), r) }
    }

    val helperText = infoLine ?: lensTestText?.takeIf { it.isNotEmpty() } ?: DEFAULT_HELPER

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
            if (isBack) {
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
                factory = { previewView },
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

            // Отладочный чип зума
            Text(
                text = String.format(Locale.US, "zoom %.2fx", zoom.ratio),
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            )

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
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                pills.forEach { pill ->
                    val selected = abs(zoom.ratio - pill.ratio) < 0.12f
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .clickable { setZoom(pill.ratio) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = pill.label,
                            color = if (selected) Yellow else Color.White,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .width(1.dp)
                        .height(20.dp)
                        .background(Color.White.copy(alpha = 0.22f))
                )
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .clickable {
                            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                                CameraSelector.LENS_FACING_FRONT
                            } else {
                                CameraSelector.LENS_FACING_BACK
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

        // Нижний ряд: галерея, затвор, ✦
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
                    .alpha(if (capturing) 0.55f else 1f)
                    .border(3.dp, Color.White, CircleShape)
                    .clickable { takePhoto() },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            }

            // ✦ Скан (пока заглушка)
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Yellow.copy(alpha = 0.16f))
                    .clickable { infoLine = "✦ Скан и наводка — следующий шаг" },
                contentAlignment = Alignment.Center
            ) {
                SparkleIcon(color = Yellow, size = 26.dp)
            }
        }
    }
}

private fun pillLabel(r: Float): String {
    val rounded = Math.round(r * 10f) / 10f
    return if (abs(rounded - rounded.toInt()) < 0.01f) {
        "${rounded.toInt()}x"
    } else {
        String.format(Locale.US, "%.1fx", rounded)
    }
}

private suspend fun <T> ListenableFuture<T>.awaitResult(executor: Executor): T =
    suspendCancellableCoroutine { cont ->
        addListener({
            try {
                cont.resume(get())
            } catch (e: Throwable) {
                cont.resumeWithException(e)
            }
        }, executor)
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
