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

/** Прямоугольник в нормализованных координатах видоискателя (0..1). */
data class TargetBox(val label: String, val l: Float, val t: Float, val r: Float, val b: Float) {
    val cx: Float get() = (l + r) / 2f
    val cy: Float get() = (t + b) / 2f
    val w: Float get() = r - l
    val h: Float get() = b - t
}

data class PillInfo(val label: String, val effectiveZoom: Float)

data class GuideEval(
    val live: DetBox?,
    val arrow: String?,
    val zoomHintLabel: String?,
    val words: String,
    val tip: String,
    val ready: Boolean
)

/** Быстрый скан без ИИ: главный объект по мнению детектора (уверенный и крупный). */
fun pickSubject(dets: List<DetBox>): DetBox? {
    if (dets.isEmpty()) return null
    val good = dets.filter { it.score >= 0.35f && it.w * it.h in 0.012f..0.85f }
    val pool = if (good.isNotEmpty()) good else dets
    return pool.maxByOrNull { it.score * (0.5f + sqrt(it.w * it.h)) }
}

/** Быстрый скан без ИИ: целевой кадр вокруг объекта (55% кадра, ближайшее пересечение третей). */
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

/** Выбираем живой бокс: сначала нужного класса рядом с якорем, иначе любой уверенный рядом с якорем. */
fun chooseLive(dets: List<DetBox>, coco: String, anchorX: Float, anchorY: Float): DetBox? {
    if (dets.isEmpty()) return null
    val c = coco.trim().lowercase()
    val exact = dets.filter { it.label.trim().lowercase() == c && it.score >= 0.22f }
    val pool = when {
        exact.isNotEmpty() -> exact
        else -> dets.filter { it.score >= 0.35f }
    }
    if (pool.isEmpty()) return null
    return pool.minByOrNull {
        val dx = it.cx - anchorX
        val dy = it.cy - anchorY
        dx * dx + dy * dy
    }
}

private class Move(val arrow: String?, val words: String)

/** Куда двигать телефон, чтобы объект (live) попал в точку (tx, ty). */
private fun moveTo(tx: Float, ty: Float, live: DetBox, tolX: Float, tolY: Float): Move {
    val dx = tx - live.cx
    val dy = ty - live.cy
    val moveLeft = dx > tolX      // цель правее объекта → повернуть телефон влево
    val moveRight = dx < -tolX
    val moveUp = dy > tolY        // цель ниже объекта → наклонить телефон вверх
    val moveDown = dy < -tolY
    val arrow: String? = when {
        !moveLeft && !moveRight && !moveUp && !moveDown -> null
        abs(dx) / tolX >= abs(dy) / tolY -> if (moveLeft) "←" else "→"
        else -> if (moveUp) "↑" else "↓"
    }
    val list = ArrayList<String>()
    if (moveLeft) list.add("влево")
    if (moveRight) list.add("вправо")
    if (moveUp) list.add("вверх")
    if (moveDown) list.add("вниз")
    return Move(arrow, list.joinToString(" и "))
}

/** Фаза 1: жёлтая рамка (кроп от ИИ) видна, ведём объект в рамку и подсказываем зум. */
fun evaluateAiFrame(plan: AiPlan, choices: List<PillInfo>, currentLabel: String, live: DetBox?): GuideEval {
    val t = plan.crop
    val curEff = choices.firstOrNull { it.label == currentLabel }?.effectiveZoom ?: 1f
    val desiredEff = plan.scanEff * plan.zoom
    var zoomHint: String? = null
    if (desiredEff > curEff * 1.12f) {
        zoomHint = choices.filter { it.effectiveZoom > curEff + 0.01f && it.effectiveZoom >= desiredEff * 0.88f }
            .minByOrNull { it.effectiveZoom }?.label
            ?: choices.filter { it.effectiveZoom > curEff + 0.01f }.maxByOrNull { it.effectiveZoom }?.label
    }
    if (live == null) {
        return GuideEval(null, null, zoomHint, "", plan.tip, false)
    }
    val m = moveTo(t.cx, t.cy, live, max(t.w * 0.22f, 0.045f), max(t.h * 0.22f, 0.045f))
    val liveMax = max(live.w, live.h)
    val tMax = max(t.w, t.h)
    val sizeOk = liveMax >= tMax * 0.78f
    val canZoomMore = choices.any { it.effectiveZoom > curEff + 0.01f }
    val ready = m.arrow == null && zoomHint == null && (sizeOk || !canZoomMore)
    val tip = if (ready) {
        "Готово — держи ровно…"
    } else {
        val sb = StringBuilder(plan.tip)
        if (m.words.isNotEmpty()) sb.append(" · поверни ").append(m.words)
        if (zoomHint != null) sb.append(" · нажми ").append(zoomHint)
        sb.toString()
    }
    return GuideEval(live, m.arrow, zoomHint, m.words, tip, ready)
}

/** Фаза 2 (после приближения): рамка скрыта, держим объект по центру и достаточно крупно. */
fun evaluateAiIsolated(plan: AiPlan, choices: List<PillInfo>, currentLabel: String, live: DetBox?): GuideEval {
    val curEff = choices.firstOrNull { it.label == currentLabel }?.effectiveZoom ?: 1f
    val canZoomMore = choices.any { it.effectiveZoom > curEff + 0.01f }
    if (live == null) {
        val noneClass = plan.coco.isBlank() || plan.coco == "none"
        return if (noneClass) {
            GuideEval(null, null, null, "", "Снимай — кадр твой", true)
        } else {
            GuideEval(null, null, null, "", "Наведись на ${plan.short}", false)
        }
    }
    val m = moveTo(0.5f, 0.5f, live, 0.15f, 0.15f)
    val liveMax = max(live.w, live.h)
    var zoomHint: String? = null
    if (liveMax < 0.42f && canZoomMore) {
        zoomHint = choices.filter { it.effectiveZoom > curEff + 0.01f }
            .minByOrNull { it.effectiveZoom }?.label
    }
    val ready = m.arrow == null && zoomHint == null
    val tip = when {
        ready -> "Готово — держи ровно…"
        zoomHint != null -> "Ещё ближе: нажми $zoomHint"
        m.arrow != null -> "Держи ${plan.short} по центру: поверни ${m.words}"
        else -> plan.tip
    }
    return GuideEval(live, m.arrow, zoomHint, m.words, tip, ready)
}

private fun truncateLabel(s: String, maxLen: Int = 30): String =
    if (s.length <= maxLen) s else s.substring(0, maxLen - 1).trimEnd() + "…"

/** Оверлей наводчика: отсчёт, рамка/живой бокс/пилюля с подписью. */
@Composable
fun GuideOverlay(
    mode: GuideMode,
    isolated: Boolean,
    target: TargetBox?,
    subjectName: String?,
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

        if (mode != GuideMode.GUIDING && mode != GuideMode.READY) return@Canvas
        val live = guide?.live
        val ready = guide?.ready == true
        val arrow = guide?.arrow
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
        val bgPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            color = 0xE61C1C1E.toInt()
        }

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

        val label = truncateLabel(subjectName ?: target?.label ?: "кадр")
        val padH = 12.dp.toPx()
        val sepW = 20.dp.toPx()
        val labelW = textPaint.measureText(label)
        val actW = actPaint.measureText(action)
        val pillW = padH + labelW + sepW + actW + padH
        val pillH = 30.dp.toPx()
        val margin = 6.dp.toPx()

        fun drawPill(px: Float, py: Float) {
            nc.drawRoundRect(px, py, px + pillW, py + pillH, pillH / 2f, pillH / 2f, bgPaint)
            val baseline = py + pillH / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            nc.drawText(label, px + padH, baseline, textPaint)
            nc.drawText(action, px + padH + labelW + sepW, baseline, actPaint)
        }

        if (isolated) {
            // Верхняя пилюля по центру: "<сюжет> | Ready"
            val px = ((w - pillW) / 2f).coerceIn(margin, (w - pillW - margin).coerceAtLeast(margin))
            drawPill(px, 12.dp.toPx())
            return@Canvas
        }

        // Фаза 1: целевая рамка + пилюля под ней + якорный «+» у левого нижнего угла
        val t = target ?: return@Canvas
        val tl = t.l * w
        val tt = t.t * h
        val tw = t.w * w
        val th = t.h * h
        drawRoundRect(
            color = yellow,
            topLeft = Offset(tl, tt),
            size = Size(tw, th),
            cornerRadius = CornerRadius(14.dp.toPx()),
            style = Stroke(3.5.dp.toPx())
        )
        // маленький «+» слева у нижней части рамки
        val pcx = tl
        val pcy = tt + th * 0.62f
        val arm = 5.5.dp.toPx()
        val psw = 2.dp.toPx()
        drawLine(yellow, Offset(pcx - arm, pcy), Offset(pcx + arm, pcy), psw)
        drawLine(yellow, Offset(pcx, pcy - arm), Offset(pcx, pcy + arm), psw)

        val px = (tl + tw / 2f - pillW / 2f).coerceIn(margin, (w - pillW - margin).coerceAtLeast(margin))
        var py = tt + th + 8.dp.toPx()
        if (py + pillH > h - margin) {
            py = (tt - 8.dp.toPx() - pillH).coerceAtLeast(margin)
        }
        drawPill(px, py)
    }
}
