package com.user1.kadr

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Size
import java.util.Locale
import kotlin.math.hypot

/**
 * Пробник: собирает всё, что телефон отдаёт стороннему приложению через Camera2
 * (камеры, объективы, зумы, RAW, потоки). Ничего не меняет, только читает.
 */
object CameraProbe {

    private const val FULL35_DIAGONAL = 43.266615

    fun buildReport(context: Context): String {
        val sb = StringBuilder()
        val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        sb.appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("Сборка: ${Build.DISPLAY}")
        val ids = try {
            mgr.cameraIdList
        } catch (e: Throwable) {
            sb.appendLine("Список камер недоступен: $e")
            return sb.toString()
        }
        sb.appendLine("Публичные ID камер: ${ids.joinToString(", ")}")
        for (id in ids) {
            sb.appendLine()
            sb.appendLine("================ КАМЕРА $id ================")
            try {
                describe(mgr, id, sb, "")
            } catch (e: Throwable) {
                sb.appendLine("Ошибка: $e")
            }
        }
        return sb.toString()
    }

    private fun describe(mgr: CameraManager, id: String, sb: StringBuilder, indent: String) {
        val c = mgr.getCameraCharacteristics(id)

        val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
            CameraMetadata.LENS_FACING_BACK -> "задняя"
            CameraMetadata.LENS_FACING_FRONT -> "фронтальная"
            CameraMetadata.LENS_FACING_EXTERNAL -> "внешняя"
            else -> "неизвестно"
        }
        sb.appendLine("${indent}Направление: $facing")

        val level = c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
        sb.appendLine("${indent}Уровень Camera2: ${levelName(level)}")

        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        sb.appendLine("${indent}Возможности: ${caps.joinToString(", ") { capName(it) }}")

        // Сенсор
        val pixelArray = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val physical = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val pixelText = pixelArray?.let { "${it.width}x${it.height}" } ?: "?"
        val activeText = active?.let { "${it.width()}x${it.height()} @(${it.left},${it.top})" } ?: "?"
        sb.appendLine("${indent}Сенсор: пикселей $pixelText, активная область $activeText")
        if (physical != null) {
            sb.appendLine("${indent}Физический размер: ${fmt(physical.width)} x ${fmt(physical.height)} мм")
        }

        // Оптика
        val fls = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: floatArrayOf()
        val aps = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES) ?: floatArrayOf()
        sb.appendLine("${indent}Фокусные (мм): ${fls.joinToString(", ") { fmt(it) }}")
        sb.appendLine("${indent}Диафрагмы: ${aps.joinToString(", ") { fmt(it) }}")
        val diag = if (physical != null) hypot(physical.width.toDouble(), physical.height.toDouble()) else 0.0
        if (diag > 0.0 && fls.isNotEmpty()) {
            val eq = fls.map { it.toDouble() / diag * FULL35_DIAGONAL }
            sb.appendLine("${indent}Эквивалент 35 мм: ${eq.joinToString(", ") { fmt1(it) }} мм")
        }

        // Зум
        val maxDigital = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)
        sb.appendLine("${indent}Макс. цифровой зум: ${maxDigital?.let { fmt(it) } ?: "?"}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zr = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            sb.appendLine("${indent}Диапазон zoom ratio: ${zr?.let { "${fmt(it.lower)} .. ${fmt(it.upper)}" } ?: "?"}")
        }

        // Фокус, стабилизация, вспышка
        val af = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        val hasFlash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        sb.appendLine("${indent}AF режимы: ${af?.joinToString(", ") { afName(it) } ?: "?"}")
        sb.appendLine("${indent}OIS: ${if (ois != null && ois.isNotEmpty()) "есть" else "нет"}; вспышка: ${if (hasFlash) "есть" else "нет"}")

        // Экспозиция / ISO
        val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val exp = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        if (iso != null) sb.appendLine("${indent}ISO: ${iso.lower} .. ${iso.upper}")
        if (exp != null) sb.appendLine("${indent}Выдержка: ${fmtNs(exp.lower)} .. ${fmtNs(exp.upper)}")

        // Физические камеры внутри логической (API 28+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val physIds = try {
                c.physicalCameraIds
            } catch (e: Throwable) {
                emptySet<String>()
            }
            if (physIds.isNotEmpty()) {
                sb.appendLine("${indent}Физические камеры внутри логической: ${physIds.joinToString(", ")}")
                for (pid in physIds) {
                    sb.appendLine("${indent}  --- физ. камера $pid ---")
                    try {
                        describeBrief(mgr, pid, sb, "$indent  ")
                    } catch (e: Throwable) {
                        sb.appendLine("${indent}  Нет доступа к характеристикам: $e")
                    }
                }
            }
        }

        // Потоки
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map != null) {
            val rawSupported = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW)
            sb.appendLine("${indent}JPEG (топ): ${sizeList(safeSizes { map.getOutputSizes(ImageFormat.JPEG) })}")
            sb.appendLine("${indent}YUV (топ): ${sizeList(safeSizes { map.getOutputSizes(ImageFormat.YUV_420_888) })}")
            sb.appendLine("${indent}RAW: ${if (rawSupported) sizeList(safeSizes { map.getOutputSizes(ImageFormat.RAW_SENSOR) }) else "нет (RAW не заявлен)"}")
            sb.appendLine("${indent}Превью PRIVATE (топ): ${sizeList(safeSizes { map.getOutputSizes(ImageFormat.PRIVATE) })}")
        }

        // FPS
        val fps = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        if (fps != null) {
            sb.appendLine("${indent}FPS диапазоны: ${fps.joinToString(", ") { "${it.lower}-${it.upper}" }}")
        }
    }

    private fun describeBrief(mgr: CameraManager, id: String, sb: StringBuilder, indent: String) {
        val c = mgr.getCameraCharacteristics(id)
        val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
            CameraMetadata.LENS_FACING_BACK -> "задняя"
            CameraMetadata.LENS_FACING_FRONT -> "фронтальная"
            CameraMetadata.LENS_FACING_EXTERNAL -> "внешняя"
            else -> "неизвестно"
        }
        sb.appendLine("${indent}Направление: $facing")
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        sb.appendLine("${indent}Возможности: ${caps.joinToString(", ") { capName(it) }}")
        val pixelArray = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val physical = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        sb.appendLine("${indent}Сенсор: ${pixelArray?.let { "${it.width}x${it.height}" } ?: "?"}" +
            (physical?.let { "; размер ${fmt(it.width)} x ${fmt(it.height)} мм" } ?: ""))

        val fls = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: floatArrayOf()
        val aps = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES) ?: floatArrayOf()
        sb.appendLine("${indent}Фокусные (мм): ${fls.joinToString(", ") { fmt(it) }}; диафрагмы: ${aps.joinToString(", ") { fmt(it) }}")
        val diag = if (physical != null) hypot(physical.width.toDouble(), physical.height.toDouble()) else 0.0
        if (diag > 0.0 && fls.isNotEmpty()) {
            val eq = fls.map { it.toDouble() / diag * FULL35_DIAGONAL }
            sb.appendLine("${indent}Эквивалент 35 мм: ${eq.joinToString(", ") { fmt1(it) }} мм")
        }
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map != null) {
            sb.appendLine("${indent}JPEG (топ): ${sizeList(safeSizes { map.getOutputSizes(ImageFormat.JPEG) })}")
            sb.appendLine("${indent}YUV (топ): ${sizeList(safeSizes { map.getOutputSizes(ImageFormat.YUV_420_888) })}")
        }
    }

    private fun sizeList(sizes: List<Size>?): String {
        if (sizes == null || sizes.isEmpty()) return "нет"
        return sizes.sortedByDescending { it.width.toLong() * it.height.toLong() }
            .take(8)
            .joinToString(", ") { "${it.width}x${it.height}" }
    }

    private inline fun safeSizes(block: () -> Array<Size>?): List<Size>? =
        try {
            block()?.toList()
        } catch (e: Throwable) {
            null
        }

    private fun levelName(level: Int?): String = when (level) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "неизвестно ($level)"
    }

    private fun capName(cap: Int): String = when (cap) {
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE -> "BACKWARD_COMPATIBLE"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> "MANUAL_SENSOR"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING -> "MANUAL_POST_PROCESSING"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW -> "RAW"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING -> "PRIVATE_REPROCESSING"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS -> "READ_SENSOR_SETTINGS"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE -> "BURST_CAPTURE"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING -> "YUV_REPROCESSING"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT -> "DEPTH_OUTPUT"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO -> "HIGH_SPEED_VIDEO"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MOTION_TRACKING -> "MOTION_TRACKING"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA -> "LOGICAL_MULTI_CAMERA"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME -> "MONOCHROME"
        else -> "cap$cap"
    }

    private fun afName(mode: Int): String = when (mode) {
        CameraMetadata.CONTROL_AF_MODE_OFF -> "OFF"
        CameraMetadata.CONTROL_AF_MODE_AUTO -> "AUTO"
        CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO -> "CONTINUOUS_VIDEO"
        CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE -> "CONTINUOUS_PICTURE"
        CameraMetadata.CONTROL_AF_MODE_EDOF -> "EDOF"
        CameraMetadata.CONTROL_AF_MODE_MACRO -> "MACRO"
        else -> "af$mode"
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)
    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)

    private fun fmtNs(ns: Long): String = when {
        ns >= 1_000_000_000L -> String.format(Locale.US, "%.2f с", ns / 1_000_000_000.0)
        ns >= 1_000_000L -> String.format(Locale.US, "%.1f мс", ns / 1_000_000.0)
        ns >= 1_000L -> String.format(Locale.US, "%.1f мкс", ns / 1_000.0)
        else -> "$ns нс"
    }
}
