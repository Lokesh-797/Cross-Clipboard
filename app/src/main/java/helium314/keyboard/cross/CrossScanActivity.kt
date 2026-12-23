// SPDX-License-Identifier: GPL-3.0-only
@file:Suppress("DEPRECATION") // android.hardware.Camera: small and enough for reading one QR code on minSdk 21

package helium314.keyboard.cross

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.hardware.Camera
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/** In-app QR scanner: shows the camera, returns the text as "SCAN_RESULT" and closes the camera again. */
class CrossScanActivity : Activity(), SurfaceHolder.Callback, Camera.PreviewCallback {
    private var camera: Camera? = null
    private var holder: SurfaceHolder? = null
    private lateinit var preview: SurfaceView
    private var width = 0
    private var height = 0
    @Volatile private var done = false
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = SurfaceView(this)
        root.addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        root.addView(QrOverlayView(this), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val d = resources.displayMetrics.density
        root.addView(TextView(this).apply {
            text = "Scan QR code"
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply {
            topMargin = (56 * d).toInt()
        })
        root.addView(TextView(this).apply {
            text = "Point the camera at the pairing QR code\nTap back to cancel"
            textSize = 14.5f
            gravity = Gravity.CENTER
            setTextColor(0xEEFFFFFF.toInt())
            setLineSpacing((4 * d), 1f)
            setPadding((24 * d).toInt(), (16 * d).toInt(), (24 * d).toInt(), (48 * d).toInt())
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        preview.holder.addCallback(this)
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) start()
        else fail("Camera permission is needed to scan the QR code")
    }

    override fun surfaceCreated(h: SurfaceHolder) { holder = h; start() }
    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, ht: Int) {}
    override fun surfaceDestroyed(h: SurfaceHolder) { stop(); holder = null }

    override fun onResume() { super.onResume(); start() }
    override fun onPause() { super.onPause(); stop() }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun start() {
        val surface = holder ?: return
        if (camera != null || done) return
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val info = Camera.CameraInfo()
            val id = (0 until Camera.getNumberOfCameras()).firstOrNull {
                Camera.getCameraInfo(it, info)
                info.facing == Camera.CameraInfo.CAMERA_FACING_BACK
            } ?: 0
            Camera.getCameraInfo(id, info)
            val cam = Camera.open(id)
            camera = cam
            val params = cam.parameters
            // largest preview up to 1080p: sharp enough for the code, still quick to decode
            val size = params.supportedPreviewSizes.filter { it.width * it.height <= 1920 * 1080 }
                .maxByOrNull { it.width * it.height } ?: params.previewSize
            params.setPreviewSize(size.width, size.height)
            if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in params.supportedFocusModes)
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            cam.parameters = params
            width = size.width
            height = size.height
            cam.setDisplayOrientation(info.orientation % 360) // the activity is locked to portrait
            fit(size.height, size.width)
            cam.setPreviewDisplay(surface)
            cam.startPreview()
            cam.setOneShotPreviewCallback(this)
        } catch (e: Exception) {
            stop()
            fail("Connection failed: could not open the camera")
        }
    }

    /** Keeps the portrait preview undistorted, covering the screen. */
    private fun fit(w: Int, h: Int) {
        val parent = preview.parent as FrameLayout
        parent.post {
            val scale = maxOf(parent.width.toFloat() / w, parent.height.toFloat() / h)
            preview.layoutParams = FrameLayout.LayoutParams((w * scale).toInt(), (h * scale).toInt(), Gravity.CENTER)
        }
    }

    private fun stop() {
        val cam = camera ?: return
        camera = null
        try {
            cam.setOneShotPreviewCallback(null)
            cam.stopPreview()
        } catch (_: Exception) { }
        cam.release()
    }

    override fun onPreviewFrame(data: ByteArray, source: Camera) {
        val w = width
        val h = height
        Thread {
            val text = try {
                reader.decodeWithState(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)))).text
            } catch (_: Exception) {
                null
            } finally {
                reader.reset()
            }
            runOnUiThread {
                val cam = camera ?: return@runOnUiThread
                if (text == null) cam.setOneShotPreviewCallback(this)
                else {
                    done = true
                    stop()
                    setResult(RESULT_OK, Intent().putExtra("SCAN_RESULT", text))
                    finish()
                }
            }
        }.start()
    }

    /** Clean translucent dark overlay with a clear rounded-square cutout and white corner brackets. */
    private class QrOverlayView(context: android.content.Context) : android.view.View(context) {
        private val dimPaint = Paint().apply { color = 0xAA000000.toInt() }
        private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4f * context.resources.displayMetrics.density
        }
        private val cutout = RectF()

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val d = resources.displayMetrics.density
            val size = (minOf(width, height) * 0.68f).coerceAtMost(280f * d)
            val left = (width - size) / 2f
            val top = (height - size) / 2f - (24f * d)
            val right = left + size
            val bottom = top + size
            val r = 14f * d
            cutout.set(left, top, right, bottom)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            canvas.drawRoundRect(cutout, r, r, clearPaint)
            val len = 34f * d
            // Top-left bracket
            canvas.drawArc(left, top, left + r * 2, top + r * 2, 180f, 90f, false, bracketPaint)
            canvas.drawLine(left, top + r, left, top + len, bracketPaint)
            canvas.drawLine(left + r, top, left + len, top, bracketPaint)
            // Top-right bracket
            canvas.drawArc(right - r * 2, top, right, top + r * 2, 270f, 90f, false, bracketPaint)
            canvas.drawLine(right - len, top, right - r, top, bracketPaint)
            canvas.drawLine(right, top + r, right, top + len, bracketPaint)
            // Bottom-left bracket
            canvas.drawArc(left, bottom - r * 2, left + r * 2, bottom, 90f, 90f, false, bracketPaint)
            canvas.drawLine(left, bottom - len, left, bottom - r, bracketPaint)
            canvas.drawLine(left + r, bottom, left + len, bottom, bracketPaint)
            // Bottom-right bracket
            canvas.drawArc(right - r * 2, bottom - r * 2, right, bottom, 0f, 90f, false, bracketPaint)
            canvas.drawLine(right - len, bottom, right - r, bottom, bracketPaint)
            canvas.drawLine(right, bottom - len, right, bottom - r, bracketPaint)
        }
    }
}
