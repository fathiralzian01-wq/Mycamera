package com.kamu.mycamera

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.*
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var grid: GridOverlay
    private lateinit var shutter: View
    private lateinit var modeBtn: TextView
    private lateinit var flashBtn: TextView

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashOn = false
    private var videoMode = false
    private var gridOn = true
    private var watermarkOn = true
    private var watermarkText = Build.MODEL

    private var zoomAnimator: ValueAnimator? = null
    private var zoomTarget = 1f
    private val io = Executors.newSingleThreadExecutor()

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { if (it[Manifest.permission.CAMERA] == true) startCamera() else finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        buildUi()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            startCamera()
        else permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    // ---------------- UI ----------------
    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun chip(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 13f
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(Color.argb(90, 255, 255, 255))
        }
        setOnClickListener { onClick() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        grid = GridOverlay(this)
        root.addView(previewView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        root.addView(grid, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        // top bar
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(36), dp(8), dp(8))
        }
        flashBtn = chip("Flash: Off") {
            flashOn = !flashOn
            applyFlash()
        }
        val gridBtn = chip("Grid") { gridOn = !gridOn; grid.visibility = if (gridOn) View.VISIBLE else View.GONE }
        val wmBtn = chip("Watermark") { showWatermarkDialog() }
        top.addView(flashBtn); top.addView(gridBtn); top.addView(wmBtn)
        for (i in 0 until top.childCount)
            (top.getChildAt(i).layoutParams as LinearLayout.LayoutParams).setMargins(dp(4), 0, dp(4), 0)
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // bottom
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, dp(28))
        }
        val zoomRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        for (z in listOf(1f, 2f, 3f, 5f)) {
            val c = chip("${z.toInt()}x") { smoothZoomTo(z) }
            zoomRow.addView(c); (c.layoutParams as LinearLayout.LayoutParams).setMargins(dp(6), 0, dp(6), 0)
        }
        val ctrl = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(16), dp(24), 0)
        }
        modeBtn = chip("PHOTO") { toggleMode() }
        shutter = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(4), Color.argb(150, 255, 255, 255))
            }
            setOnClickListener { onShutter() }
        }
        val flip = chip("Flip") {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }
        ctrl.addView(modeBtn, LinearLayout.LayoutParams(0, -2, 1f))
        ctrl.addView(shutter, LinearLayout.LayoutParams(dp(76), dp(76)))
        ctrl.addView(flip, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(zoomRow)
        bottom.addView(ctrl, LinearLayout.LayoutParams(-1, -2))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        // pinch zoom (dihaluskan)
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val zs = camera?.cameraInfo?.zoomState?.value ?: return true
                zoomTarget = (zoomTarget * d.scaleFactor).coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
                val cur = zs.zoomRatio
                camera?.cameraControl?.setZoomRatio(cur + (zoomTarget - cur) * 0.25f)
                return true
            }
        })
        previewView.setOnTouchListener { _, e -> scale.onTouchEvent(e); true }

        setContentView(root)
    }

    private fun showWatermarkDialog() {
        val input = EditText(this).apply {
            setText(watermarkText); inputType = InputType.TYPE_CLASS_TEXT
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Watermark")
            .setView(input)
            .setPositiveButton("Simpan (On)") { _, _ ->
                watermarkText = input.text.toString(); watermarkOn = true
            }
            .setNeutralButton("Matikan") { _, _ -> watermarkOn = false }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------------- Kamera ----------------
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
            val recorder = Recorder.Builder().setQualitySelector(
                QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))
            ).build()
            videoCapture = VideoCapture.Builder(recorder)
                .setVideoStabilizationEnabled(true)   // stabilisasi video
                .build()
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this,
                CameraSelector.Builder().requireLensFacing(lensFacing).build(),
                preview, imageCapture, videoCapture
            )
            zoomTarget = 1f
            applyFlash()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun applyFlash() {
        flashBtn.text = if (flashOn) "Flash: On" else "Flash: Off"
        imageCapture?.flashMode = if (flashOn) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        // saat video, flash = torch
        camera?.cameraControl?.enableTorch(flashOn && videoMode && recording != null)
    }

    /** Zoom halus: animasi zoomRatio dengan easing */
    private fun smoothZoomTo(target: Float, durationMs: Long = 450) {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value ?: return
        val end = target.coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
        zoomTarget = end
        zoomAnimator?.cancel()
        zoomAnimator = ValueAnimator.ofFloat(zs.zoomRatio, end).apply {
            duration = durationMs
            interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
            addUpdateListener { cam.cameraControl.setZoomRatio(it.animatedValue as Float) }
            start()
        }
    }

    private fun toggleMode() {
        if (recording != null) return
        videoMode = !videoMode
        modeBtn.text = if (videoMode) "VIDEO" else "PHOTO"
        (shutter.background as android.graphics.drawable.GradientDrawable)
            .setColor(if (videoMode) Color.parseColor("#FF3B30") else Color.WHITE)
    }

    private fun onShutter() {
        if (!videoMode) takePhoto() else toggleRecording()
    }

    // ---------------- Foto ----------------
    private fun takePhoto() {
        val ic = imageCapture ?: return
        val tmp = File(cacheDir, "tmp_${System.currentTimeMillis()}.jpg")
        ic.takePicture(ImageCapture.OutputFileOptions.Builder(tmp).build(), io,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    try { processAndSave(tmp); toast("Foto tersimpan") }
                    catch (e: Exception) { toast("Gagal simpan: ${e.message}") }
                    finally { tmp.delete() }
                }
                override fun onError(e: ImageCaptureException) { toast("Error: ${e.message}") }
            })
    }

    private fun processAndSave(file: File) {
        val name = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MyCamera")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)!!
        val rot = when (ExifInterface(file.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (!watermarkOn) {
            contentResolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
            return
        }
        var bmp = BitmapFactory.decodeFile(file.absolutePath)
        if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height,
            Matrix().apply { postRotate(rot) }, true)
        if (!bmp.isMutable) bmp = bmp.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = bmp.width * 0.035f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(6f, 0f, 2f, Color.argb(160, 0, 0, 0))
        }
        c.drawText(watermarkText, bmp.width / 2f, bmp.height - bmp.height * 0.03f, p)
        contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bmp.recycle()
    }

    // ---------------- Video ----------------
    @SuppressLint("MissingPermission")
    private fun toggleRecording() {
        val vc = videoCapture ?: return
        if (recording != null) {
            recording?.stop(); recording = null
            camera?.cameraControl?.enableTorch(false)
            (shutter.background as android.graphics.drawable.GradientDrawable)
                .setColor(Color.parseColor("#FF3B30"))
            toast("Video tersimpan")
            return
        }
        val name = "VID_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MyCamera")
        }
        val out = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv).build()
        var pending = vc.output.prepareRecording(this, out)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            pending = pending.withAudioEnabled()
        recording = pending.start(ContextCompat.getMainExecutor(this)) { }
        if (flashOn) camera?.cameraControl?.enableTorch(true)
        (shutter.background as android.graphics.drawable.GradientDrawable)
            .setColor(Color.parseColor("#8B0000"))
    }

    private fun toast(m: String) = runOnUiThread { Toast.makeText(this, m, Toast.LENGTH_SHORT).show() }
}
