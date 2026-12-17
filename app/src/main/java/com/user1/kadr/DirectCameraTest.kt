package com.user1.kadr

import android.content.Context
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Пробует открыть «скрытые» физические камеры (2, 3, 4) напрямую по ID.
 * Если vivo разрешает — сможем снимать на телевик без цифрового зума.
 * Ничего не меняет в системе, камеры сразу закрываются.
 */
object DirectCameraTest {

    fun run(context: Context, ids: List<String>): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return ""
        val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val parts = ArrayList<String>()
        for (id in ids) {
            val latch = CountDownLatch(1)
            var text = "?"
            val cb = object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    text = "да"
                    camera.close()
                    latch.countDown()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    text = "отключена"
                    camera.close()
                    latch.countDown()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    text = "ошибка $error"
                    camera.close()
                    latch.countDown()
                }
            }
            try {
                mgr.openCamera(id, mainExecutor, cb)
                latch.await(1500, TimeUnit.MILLISECONDS)
                if (text == "?") text = "нет ответа"
            } catch (e: Throwable) {
                text = if (e is IllegalArgumentException) "скрыта" else "нельзя (${e.javaClass.simpleName})"
            }
            parts.add("$id — $text")
        }
        return "Прямой доступ: " + parts.joinToString(", ")
    }
}
