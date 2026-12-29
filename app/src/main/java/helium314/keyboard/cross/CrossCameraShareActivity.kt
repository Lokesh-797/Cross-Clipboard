// SPDX-License-Identifier: GPL-3.0-only
@file:Suppress("DEPRECATION") // android.hardware.Camera: enough for a preview stream and photos on minSdk 21

package helium314.keyboard.cross

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.Camera
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Shows this phone's camera on the PC. Zoom, flash, switching and capture work from both sides. */
class CrossCameraShareActivity : Activity(), SurfaceHolder.Callback {
    private var camera: Camera? = null
    private var holder: SurfaceHolder? = null
    private lateinit var preview: SurfaceView
    private lateinit var status: TextView
    private lateinit var link: CrossRemoteLink
    private var front = false
    private var torch = false
    private var flashButton: TextView? = null
    private var rotation = 90
    private var capturing = false
    private val encoder = Executors.newSingleThreadExecutor()
    private val encoding = AtomicBoolean()
    @Volatile private var connected = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        link = CrossRemoteLink(this, "camera", { text, ok ->
            connected = ok
            status.text = text
            status.setTextColor(if (ok) 0xFF3CE08E.toInt() else 0xFFF6BD41.toInt())
        }, ::onCommand, "Camera share")
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = SurfaceView(this)
        root.addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        status = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(36), dp(12), dp(8))
            setBackgroundColor(0x88000000.toInt())
        }
        root.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        val bar = LinearLayout(this).apply {
            setPadding(dp(4), dp(10), dp(4), dp(24))
            setBackgroundColor(0x88000000.toInt())
        }
        listOf("Zoom −" to "zoom-", "Zoom +" to "zoom+", "Flash" to "flash", "Switch" to "switch", "Capture" to "capture")
            .forEach { (name, command) ->
                val btn = TextView(this).apply {
                    text = name
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setPadding(0, dp(14), 0, dp(14))
                    background = CrossRemoteDialogs.glass(context)
                    setOnClickListener { onCommand(command) }
                }
                if (command == "flash") flashButton = btn
                bar.addView(btn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(3); rightMargin = dp(3) })
            }
        root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        preview.holder.addCallback(this)
        if (Build.VERSION.SDK_INT >= 23 && !allowed()) requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    private fun allowed() = Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) start()
        else {
            toast("Camera permission is needed to share the camera")
            finish()
        }
    }

    override fun surfaceCreated(h: SurfaceHolder) { holder = h; start() }
    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, ht: Int) {}
    override fun surfaceDestroyed(h: SurfaceHolder) { stop(); holder = null }

    override fun onResume() {
        super.onResume()
        start()
        link.start()
    }

    override fun onPause() {
        super.onPause()
        link.stop() // the camera is never shared while this screen is not visible
        stop()
    }

    override fun onDestroy() {
        encoder.shutdownNow()
        super.onDestroy()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun start() {
        val surface = holder ?: return
        if (camera != null || !allowed()) return
        try {
            val info = Camera.CameraInfo()
            val wanted = if (front) Camera.CameraInfo.CAMERA_FACING_FRONT else Camera.CameraInfo.CAMERA_FACING_BACK
            val id = (0 until Camera.getNumberOfCameras()).firstOrNull {
                Camera.getCameraInfo(it, info)
                info.facing == wanted
            } ?: 0
            Camera.getCameraInfo(id, info)
            val cam = Camera.open(id)
            camera = cam
            capturing = false
            torch = false
            flashButton?.isSelected = false
            rotation = info.orientation % 360 // how far the raw picture must be turned to be upright
            val params = cam.parameters
            val size = params.supportedPreviewSizes.filter { it.width * it.height <= 1280 * 720 }
                .maxByOrNull { it.width * it.height } ?: params.previewSize
            params.setPreviewSize(size.width, size.height)
            params.previewFormat = ImageFormat.NV21
            // photos: the largest the camera offers, up to about 24 megapixels so they can be sent
            params.supportedPictureSizes.filter { it.width.toLong() * it.height <= 24_000_000L }
                .maxByOrNull { it.width.toLong() * it.height }?.let { params.setPictureSize(it.width, it.height) }
            params.jpegQuality = 92
            params.setRotation(rotation)
            if (params.supportedFocusModes?.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) == true)
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            cam.parameters = params
            cam.setDisplayOrientation(if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT)
                (360 - info.orientation % 360) % 360 else info.orientation % 360)
            fit(size.height, size.width)
            cam.setPreviewDisplay(surface)
            val width = size.width
            val height = size.height
            cam.setPreviewCallback { data, _ -> if (data != null) stream(data, width, height, rotation) }
            cam.startPreview()
        } catch (e: Exception) {
            stop()
            toast("Could not open the camera")
        }
    }

    /** Turns preview pictures into JPEG, skipping those that arrive while the last one is still being made. */
    private fun stream(data: ByteArray, width: Int, height: Int, turn: Int) {
        if (!connected || encoder.isShutdown || !encoding.compareAndSet(false, true)) return
        encoder.execute {
            try {
                val out = ByteArrayOutputStream()
                out.write(turn shr 8)
                out.write(turn and 0xFF)
                YuvImage(data, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), 60, out)
                link.frame(out.toByteArray())
                Thread.sleep(40) // at most about 20 pictures a second
            } catch (_: Exception) {
            } finally {
                encoding.set(false)
            }
        }
    }

    private fun fit(w: Int, h: Int) {
        val parent = preview.parent as FrameLayout
        parent.post {
            val scale = minOf(parent.width.toFloat() / w, parent.height.toFloat() / h)
            preview.layoutParams = FrameLayout.LayoutParams((w * scale).toInt(), (h * scale).toInt(), Gravity.CENTER)
        }
    }

    private fun stop() {
        val cam = camera ?: return
        camera = null
        try {
            cam.setPreviewCallback(null)
            cam.stopPreview()
        } catch (_: Exception) { }
        cam.release()
    }

    private fun onCommand(command: String) {
        if (command.startsWith("saved ")) {
            toast("Saved on the PC: ${command.substring(6)}")
            return
        }
        val cam = camera ?: return
        try {
            when (command) {
                "switch" -> {
                    if (Camera.getNumberOfCameras() < 2 || capturing) return
                    stop()
                    front = !front
                    start()
                }
                "zoom+", "zoom-" -> {
                    val params = cam.parameters
                    if (!params.isZoomSupported) return toastUnit("Zoom is not supported by this camera")
                    val step = maxOf(1, params.maxZoom / 10)
                    params.zoom = (params.zoom + if (command == "zoom+") step else -step).coerceIn(0, params.maxZoom)
                    cam.parameters = params
                }
                "flash" -> {
                    val params = cam.parameters
                    if (params.supportedFlashModes?.contains(Camera.Parameters.FLASH_MODE_TORCH) != true)
                        return toastUnit("This camera has no flash")
                    torch = !torch
                    flashButton?.isSelected = torch
                    params.flashMode = if (torch) Camera.Parameters.FLASH_MODE_TORCH else Camera.Parameters.FLASH_MODE_OFF
                    cam.parameters = params
                }
                "capture" -> capture(cam)
            }
        } catch (e: Exception) {
            toast("The camera could not do that")
        }
    }

    private fun toastUnit(text: String) {
        toast(text)
    }

    private fun capture(cam: Camera) {
        if (capturing) return
        if (!connected) return toastUnit("Not connected to the PC, so the photo cannot be saved there")
        capturing = true
        cam.takePicture(null, null) { data, source ->
            capturing = false
            if (data == null || !link.photo(data)) toast("Could not send the photo") else toast("Photo sent")
            try {
                if (camera === source) source.startPreview()
            } catch (_: Exception) { }
        }
    }
}
