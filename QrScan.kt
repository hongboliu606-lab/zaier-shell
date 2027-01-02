package com.zaier.shell

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Camera
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlin.concurrent.thread

/**
 * 扫二维码(链接入口弹窗里的扫码按钮):相机预览 + ZXing 解码,
 * 扫到内容回调给链接入口直接播/加载。不加新库,用已有的 ZXing core。
 */
object QrScan {
    const val REQ_CAMERA = 4711
    private var pending: ((String) -> Unit)? = null
    private var pendingAct: Activity? = null

    fun show(act: Activity, onResult: (String) -> Unit) {
        if (ContextCompat.checkSelfPermission(act, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) {
            pending = onResult; pendingAct = act
            ActivityCompat.requestPermissions(
                act, arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        openScanner(act, onResult)
    }

    /** MainActivity 转交相机权限结果:给了就接着打开扫码。 */
    fun onPermissionResult(granted: Boolean) {
        val act = pendingAct; val cb = pending
        pendingAct = null; pending = null
        if (act == null || cb == null) return
        if (granted) openScanner(act, cb)
        else Toast.makeText(act, "没给相机权限,扫不了码;可粘贴链接打开",
            Toast.LENGTH_LONG).show()
    }

    private fun openScanner(act: Activity, onResult: (String) -> Unit) {
        val d = { v: Int -> Ui.dp(act, v) }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(d(16), d(14), d(16), d(10))
        }
        box.addView(TextView(act).apply {
            text = "📷 扫二维码"; textSize = 18f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        box.addView(TextView(act).apply {
            text = "把二维码对准画面,扫到链接直接打开"
            textSize = 13f; setTextColor(0xB3FFFFFF.toInt())
            setPadding(0, d(4), 0, d(10))
        })
        val surface = SurfaceView(act).apply {
            layoutParams = LinearLayout.LayoutParams(-1, d(360))
        }
        box.addView(surface)
        val dlg = AlertDialog.Builder(act).setView(box)
            .setNegativeButton("取消", null).create()

        var camera: Camera? = null
        var scanning = true
        var decoding = false
        var lastDecode = 0L
        fun stopCamera() {
            scanning = false
            try {
                camera?.setPreviewCallback(null)
                camera?.stopPreview(); camera?.release()
            } catch (e: Exception) { }
            camera = null
        }
        dlg.setOnDismissListener { stopCamera() }
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                try {
                    val cam = Camera.open()
                    camera = cam
                    cam.setDisplayOrientation(90)
                    val params = cam.parameters
                    // 选接近 1280x720 的预览尺寸,解码快又够清
                    val size = params.supportedPreviewSizes
                        ?.minByOrNull { kotlin.math.abs(it.width - 1280) +
                            kotlin.math.abs(it.height - 720) }
                    if (size != null) params.setPreviewSize(size.width, size.height)
                    if (params.supportedFocusModes?.contains(
                            Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) == true)
                        params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                    cam.parameters = params
                    cam.setPreviewDisplay(holder)
                    cam.setPreviewCallback { data, c ->
                        val now = System.currentTimeMillis()
                        if (!scanning || decoding || data == null ||
                            now - lastDecode < 180) return@setPreviewCallback
                        decoding = true; lastDecode = now
                        val w = c.parameters.previewSize.width
                        val h = c.parameters.previewSize.height
                        val frame = data.copyOf()
                        thread {
                            val text = try { decode(frame, w, h) }
                                catch (e: Exception) { null }
                            decoding = false
                            if (text != null && scanning) {
                                act.runOnUiThread {
                                    if (!scanning) return@runOnUiThread
                                    stopCamera(); dlg.dismiss()
                                    onResult(text)
                                }
                            }
                        }
                    }
                    cam.startPreview()
                } catch (e: Exception) {
                    Toast.makeText(act, "相机打不开:${e.message}",
                        Toast.LENGTH_LONG).show()
                    dlg.dismiss()
                }
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) { }
            override fun surfaceDestroyed(h: SurfaceHolder) { stopCamera() }
        })
        dlg.show()
    }

    /** NV21 帧的 Y 平面转正(竖屏预览转了 90 度)后 ZXing 解码。 */
    private fun decode(data: ByteArray, w: Int, h: Int): String? {
        val rotated = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w)
            rotated[x * h + (h - 1 - y)] = data[y * w + x]
        val source = PlanarYUVLuminanceSource(
            rotated, h, w, 0, 0, h, w, false)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return try {
            MultiFormatReader().decode(bitmap).text
        } catch (e: Exception) {
            // 反色二维码再试一次
            try {
                MultiFormatReader().decode(
                    BinaryBitmap(HybridBinarizer(source.invert()))).text
            } catch (e2: Exception) { null }
        }
    }
}
