package com.user1.kadr

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Accent = Color(0xFFFFD21E)
private val Bg = Color(0xFF000000)
private val Panel = Color(0xFF141416)
private val Muted = Color(0xFF8A8A8E)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    onPrimary = Color.Black,
                    background = Bg,
                    surface = Panel,
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                var showProbe by rememberSaveable { mutableStateOf(false) }
                if (showProbe) {
                    ProbeScreen(onBack = { showProbe = false })
                } else {
                    CameraScreen(onOpenProbe = { showProbe = true })
                }
            }
        }
    }
}

@Composable
private fun ProbeScreen(onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf("") }
    var lensReport by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadingText by remember { mutableStateOf<String?>(null) }
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    fun refresh() {
        scope.launch {
            loading = true
            report = withContext(Dispatchers.Default) { CameraProbe.buildReport(context) }
            loading = false
        }
    }

    fun runLensTest() {
        scope.launch {
            loadingText = "Тестирую объективы… (~10 секунд, ничего не нажимай)"
            lensReport = withContext(Dispatchers.IO) {
                try {
                    LensProbe.run(context)
                } catch (e: Throwable) {
                    "Ошибка теста: ${e.javaClass.simpleName}: ${e.message}"
                }
            }
            loadingText = null
        }
    }

    LaunchedEffect(Unit) {
        refresh()
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    val shownText = lensReport ?: report

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                TextButton(onClick = onBack) {
                    Text("← Камера", color = Accent)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("Кадр", color = Accent, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("диагностика камер", color = Muted, fontSize = 12.sp)
            }
            TextButton(onClick = { refresh() }) {
                Text("Обновить", color = Accent)
            }
        }

        // Переключатель: отчёт / тест объективов
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ModeTab(
                text = "Отчёт камер",
                active = lensReport == null,
                modifier = Modifier.weight(1f),
                onClick = { lensReport = null }
            )
            ModeTab(
                text = "Тест объективов",
                active = lensReport != null,
                modifier = Modifier.weight(1f),
                onClick = { if (loadingText == null) runLensTest() }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { copyReport(context, shownText) },
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Копировать", fontWeight = FontWeight.Bold)
            }
            Button(
                onClick = { shareReport(context, shownText) },
                colors = ButtonDefaults.buttonColors(containerColor = Panel, contentColor = Color.White),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Поделиться")
            }
        }
        if (!hasPermission) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                "Разрешение на камеру не выдано — нажми «Обновить» и разреши, если появится запрос.",
                color = Color(0xFFFF9F0A),
                fontSize = 12.sp
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        val lt = loadingText
        if (lt != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(10.dp))
                Text(lt, color = Color.White, fontSize = 13.sp)
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
        if (loading && report.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(10.dp))
                Text("Сканирую камеры…", color = Color.White, fontSize = 14.sp)
            }
        } else {
            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text(
                    text = shownText,
                    color = Color(0xFFE8E8EA),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                "Скопируй текст кнопкой «Копировать» и пришли его в чат.",
                color = Muted,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ModeTab(text: String, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(
        text = text,
        color = if (active) Color.Black else Color.White,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Accent else Panel)
            .clickable { onClick() }
            .padding(vertical = 9.dp)
    )
}

private fun copyReport(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("camera report", text))
    Toast.makeText(context, "Скопировано", Toast.LENGTH_SHORT).show()
}

private fun shareReport(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "Отправить отчёт"))
}
