package com.user1.kadr

import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

enum class GuideMode { IDLE, SCANNING, GUIDING, READY, CAPTURING }

/** Целевой кадр (жёлтая рамка) в нормализованных координатах видоискателя. */
data class TargetBox(val ru: String, val l: Float, val t: Float, val r: Float, val b: Float) {
    val cx: Float get() = (l + r) / 2f
    val cy: Float get() = (t + b) / 2f
    val w: Float get() = r - l
    val h: Float get() = b - t
}

data class PillInfo(val label: String, val effectiveZoom: Float)

data class GuideEval(
    val live: DetBox?,
    val arrow: String?,
    val zoomInLabel: String?,
    val zoomOutLabel: String?,
    val tip: String,
    val ready: Boolean
)

/** Выбираем главный объект в кадре: уверенный и достаточно крупный. */
fun pickSubject(dets: List<DetBox>): DetBox? {
    if (dets.isEmpty()) return null
    val good = dets.filter { it.score >= 0.35f && it.w * it.h in 0.012f..0.85f }
    val pool = if (good.isNotEmpty()) good else dets
    return pool.maxByOrNull { it.score * (0.5f + sqrt(it.w * it.h)) }
}

/**
 * Строим целевой кадр: объект должен занимать ~55% кадра по большей стороне
 * и стоять в ближайшем пересечении третей (или в центре).
 */
fun buildTarget(subject: DetBox): TargetBox {
    val w = subject.w
    val h = subject.h
    val maxDim = max(w, h).coerceAtLeast(0.05f)
    val fill = 0.55f
    val k = if (maxDim >= fill) 1f else fill / maxDim
    val tw = (w * k).coerceAtMost(0.94f)
    val th = (h * k).coerceAtMost(0.94f)
    val points = listOf(
        0.333f to 0.333f, 0.667f to 0.333f,
        0.333f to 0.667f, 0.667f to 0.667f,
        0.5f to 0.5f
    )
    val p = points.minByOrNull { abs(it.first - subject.cx) + abs(it.second - subject.cy) }
        ?: (0.5f to 0.5f)
    val cx = p.first.coerceIn(0.03f + tw / 2f, 0.97f - tw / 2f)
    val cy = p.second.coerceIn(0.03f + th / 2f, 0.97f - th / 2f)
    return TargetBox(subject.ru, cx - tw / 2f, cy - th / 2f, cx + tw / 2f, cy + th / 2f)
}

/**
 * Оценка текущего положения: куда двигать телефон, какой зум нажать, готово ли.
 * Логика: если объект левее цели — телефон надо повернуть влево и т.д.
 */
fun evaluateGuidance(
    dets: List<DetBox>,
    target: TargetBox,
    pills: List<PillInfo>,
    currentLabel: String
): GuideEval {
    val same = dets.filter { it.ru == target.ru && it.score >= 0.25f }
    val pool = if (same.isNotEmpty()) same else dets.filter { it.score >= 0.30f }
    val chosen = pool.minByOrNull {
        val dx = it.cx - target.cx
        val dy = it.cy - target.cy
        dx * dx + dy * dy
    }
    if (chosen == null) {
        return GuideEval(null, null, null, null, "Ищу ${target.ru}…", false)
    }

    val dx = target.cx - chosen.cx
    val dy = target.cy - chosen.cy
    val tol = 0.06f
    val moveLeft = dx > tol      // цель правее объекта → повернуть телефон влево
    val moveRight = dx < -tol
    val moveUp = dy > tol        // цель ниже объекта → наклонить телефон вверх
    val moveDown = dy < -tol

    val arrow: String? = when {
        !moveLeft && !moveRight && !moveUp && !moveDown -> null
        abs(dx) >= abs(dy) -> if (moveLeft) "←" else "→"
        else -> if (moveUp) "↑" else "↓"
    }

    val words = ArrayList<String>()
    if (moveLeft) words.add("влево")
    if (moveRight) words.add("вправо")
    if (moveUp) words.add("вверх")
    if (moveDown) words.add("вниз")

    val liveDim = max(chosen.w, chosen.h).coerceAtLeast(0.01f)
    val targetDim = max(target.w, target.h)
    val scale = targetDim / liveDim

    val curEff = pills.firstOrNull { it.label == currentLabel }?.effectiveZoom ?: 1f
    var zoomIn: String? = null
    var zoomOut: String? = null
    if (scale > 1.20f) {
        val need = curEff * scale * 0.9f
        zoomIn = pills.filter { it.effectiveZoom > curEff + 0.01f && it.effectiveZoom >= need }
            .minByOrNull { it.effectiveZoom }?.label
        if (zoomIn == null && curEff < pills.maxOf { it.effectiveZoom } - 0.01f) {
            zoomIn = pills.maxByOrNull { it.effectiveZoom }?.label
        }
    } else if (scale < 0.70f) {
        val need = curEff * scale
        zoomOut = pills.filter { it.effectiveZoom < curEff - 0.01f }
            .minByOrNull { abs(it.effectiveZoom - need) }?.label
    }

    val ready = arrow == null && zoomIn == null && zoomOut == null
    val tip: String = if (ready) {
        "Готово — держи ровно…"
    } else {
        val sb = StringBuilder()
        if (words.isNotEmpty()) sb.append("Поверни ").append(words.joinToString(" и "))
        if (zoomIn != null) {
            if (sb.isNotEmpty()) sb.append(" и ")
            sb.append("нажми ").append(zoomIn)
        }
        if (zoomOut != null) {
            if (sb.isNotEmpty()) sb.append(" и ")
            sb.append("нажми ").append(zoomOut)
        }
        if (sb.isEmpty()) "Наведись на ${target.ru}" else sb.toString()
    }
    return GuideEval(chosen, arrow, zoomIn, zoomOut, tip, ready)
}

/** Оверлей наводчика: отсчёт, живой бокс объекта, жёлтая целевая рамка, пилюля с подписью. */
@Composable
fun GuideOverlay(
    mode: GuideMode,
    target: TargetBox?,
    guide: GuideEval?,
    countdown: Int?,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val yellow = Color(0xFFFFD21E)
        val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val nc = drawContext.canvas.nativeCanvas

        // Отсчёт 3-2-1 во время скана
        if (mode == GuideMode.SCANNING && countdown != null) {
            val paint = android.graphics.Paint().apply {
                isAntiAlias = true
                color = android.graphics.Color.WHITE
                textAlign = android.graphics.Paint.Align.CENTER
                textSize = 92.sp.toPx()
                typeface = bold
                setShadowLayer(10f, 0f, 2f, android.graphics.Color.argb(160, 0, 0, 0))
            }
            val cy = h * 0.40f
            val baseline = cy - (paint.descent() + paint.ascent()) / 2f
            nc.drawText(countdown.toString(), w / 2f, baseline, paint)
        }

        if (target == null || (mode != GuideMode.GUIDING && mode != GuideMode.READY)) return@Canvas
        val live = guide?.live
        val ready = guide?.ready == true
        val arrow = guide?.arrow

        // Живой бокс объекта (тонкий, пока не готово)
        if (live != null && !ready) {
            val l = live.l * w
            val t = live.t * h
            val r = live.r * w
            val b = live.b * h
            drawRoundRect(
                color = yellow.copy(alpha = 0.55f),
                topLeft = Offset(l, t),
                size = Size(r - l, b - t),
                cornerRadius = CornerRadius(8.dp.toPx()),
                style = Stroke(1.6.dp.toPx())
            )
        }

        // Целевая рамка
        val tl = target.l * w
        val tt = target.t * h
        val tw = target.w * w
        val th = target.h * h
        drawRoundRect(
            color = yellow,
            topLeft = Offset(tl, tt),
            size = Size(tw, th),
            cornerRadius = CornerRadius(14.dp.toPx()),
            style = Stroke(3.5.dp.toPx())
        )

        // Пилюля под рамкой: "<объект> | <действие>"
        val label = target.ru
        val action = if (ready) "Ready" else (arrow ?: "…")
        val textPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            textSize = 13.sp.toPx()
            color = android.graphics.Color.WHITE
            typeface = bold
        }
        val actPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            textSize = 13.sp.toPx()
            color = 0xFFFFD21E.toInt()
            typeface = bold
        }
        val padH = 12.dp.toPx()
        val sepW = 20.dp.toPx()
        val labelW = textPaint.measureText(label)
        val actW = actPaint.measureText(action)
        val pillW = padH + labelW + sepW + actW + padH
        val pillH = 30.dp.toPx()
        val margin = 4.dp.toPx()
        val pillX = (tl + tw / 2f - pillW / 2f).coerceIn(margin, (w - pillW - margin).coerceAtLeast(margin))
        var pillY = tt + th + 8.dp.toPx()
        if (pillY + pillH > h - margin) {
            pillY = (tt - 8.dp.toPx() - pillH).coerceAtLeast(margin)
        }
        val bgPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            color = 0xE61C1C1E.toInt()
        }
        nc.drawRoundRect(pillX, pillY, pillX + pillW, pillY + pillH, pillH / 2f, pillH / 2f, bgPaint)
        val baseline = pillY + pillH / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        nc.drawText(label, pillX + padH, baseline, textPaint)
        nc.drawText(action, pillX + padH + labelW + sepW, baseline, actPaint)
    }
}
