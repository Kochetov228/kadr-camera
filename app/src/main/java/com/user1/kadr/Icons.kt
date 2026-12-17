package com.user1.kadr

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

val AccentYellow = Color(0xFFFFD21E)

/** Четырёхлучевая «искра» ✦ — рисуем сами, чтобы не зависеть от шрифтов. */
@Composable
fun SparkleIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        fun star(cx: Float, cy: Float, r: Float, inner: Float): Path {
            val p = Path()
            for (i in 0 until 8) {
                val ang = Math.toRadians(-90.0 + i * 45.0)
                val rad = if (i % 2 == 0) r else inner
                val x = cx + (rad * cos(ang)).toFloat()
                val y = cy + (rad * sin(ang)).toFloat()
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            p.close()
            return p
        }
        drawPath(star(w * 0.43f, h * 0.57f, w * 0.38f, w * 0.10f), color)
        drawPath(star(w * 0.80f, h * 0.22f, w * 0.17f, w * 0.055f), color)
    }
}

@Composable
fun FlashIcon(on: Boolean, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val bolt = Path().apply {
            moveTo(w * 0.58f, h * 0.05f)
            lineTo(w * 0.20f, h * 0.56f)
            lineTo(w * 0.46f, h * 0.56f)
            lineTo(w * 0.40f, h * 0.95f)
            lineTo(w * 0.80f, h * 0.42f)
            lineTo(w * 0.53f, h * 0.42f)
            close()
        }
        drawPath(bolt, if (on) AccentYellow else Color.White.copy(alpha = 0.9f))
        if (!on) {
            drawLine(
                Color.Black,
                Offset(w * 0.10f, h * 0.10f),
                Offset(w * 0.90f, h * 0.90f),
                strokeWidth = 3.4.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                Color.White.copy(alpha = 0.9f),
                Offset(w * 0.14f, h * 0.14f),
                Offset(w * 0.86f, h * 0.86f),
                strokeWidth = 1.6.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun SwapCameraIcon(modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = Color.White) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.7.dp.toPx()
        drawArc(
            color = color,
            startAngle = -60f,
            sweepAngle = 240f,
            useCenter = false,
            topLeft = Offset(w * 0.15f, h * 0.15f),
            size = Size(w * 0.7f, h * 0.7f),
            style = Stroke(sw, cap = StrokeCap.Round)
        )
        val arrow = Path().apply {
            moveTo(w * 0.16f, h * 0.30f)
            lineTo(w * 0.27f, h * 0.54f)
            lineTo(w * 0.04f, h * 0.54f)
            close()
        }
        drawPath(arrow, color)
    }
}

@Composable
fun TimerIcon(modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = Color.White.copy(alpha = 0.82f)) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.5.dp.toPx()
        drawCircle(color, radius = w * 0.36f, center = Offset(w * 0.5f, h * 0.58f), style = Stroke(sw))
        drawLine(color, Offset(w * 0.5f, h * 0.06f), Offset(w * 0.5f, h * 0.2f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.10f), Offset(w * 0.66f, h * 0.10f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.5f, h * 0.58f), Offset(w * 0.5f, h * 0.38f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.5f, h * 0.58f), Offset(w * 0.63f, h * 0.64f), sw, StrokeCap.Round)
    }
}

@Composable
fun PersonIcon(modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = Color.White.copy(alpha = 0.82f)) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.5.dp.toPx()
        drawCircle(color, radius = w * 0.13f, center = Offset(w * 0.5f, h * 0.24f), style = Stroke(sw))
        drawArc(
            color = color,
            startAngle = 200f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(w * 0.24f, h * 0.42f),
            size = Size(w * 0.52f, h * 0.5f),
            style = Stroke(sw, cap = StrokeCap.Round)
        )
        drawLine(color, Offset(w * 0.27f, h * 0.64f), Offset(w * 0.10f, h * 0.40f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.73f, h * 0.64f), Offset(w * 0.90f, h * 0.40f), sw, StrokeCap.Round)
    }
}

@Composable
fun PhotoPlaceholderIcon(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Color.White.copy(alpha = 0.45f)) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.5.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.08f, h * 0.16f),
            size = Size(w * 0.84f, h * 0.68f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.10f, w * 0.10f),
            style = Stroke(sw)
        )
        drawCircle(color, radius = w * 0.08f, center = Offset(w * 0.66f, h * 0.36f))
        val mountain = Path().apply {
            moveTo(w * 0.16f, h * 0.74f)
            lineTo(w * 0.42f, h * 0.48f)
            lineTo(w * 0.58f, h * 0.64f)
            lineTo(w * 0.70f, h * 0.54f)
            lineTo(w * 0.86f, h * 0.74f)
            close()
        }
        drawPath(mountain, color)
    }
}

@Composable
fun AspectIcon(modifier: Modifier = Modifier, size: Dp = 18.dp, color: Color = Color.White) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.18f, h * 0.06f),
            size = Size(w * 0.64f, h * 0.88f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.12f, w * 0.12f),
            style = Stroke(1.6.dp.toPx())
        )
    }
}
