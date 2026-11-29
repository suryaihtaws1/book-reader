package com.surya.bookreader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var pagesCounter: TextView
    private lateinit var btnAuto: Button
    private lateinit var btnFlash: Button
    private lateinit var btnScan: Button
    private lateinit var btnOpenSettings: Button

    private val executor = Executors.newSingleThreadExecutor()
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null

    private var lastLeft = ""
    private var lastRight = ""
    private var lastFull = ""
    private var twoPages = false

    @Volatile
    private var scanning = false
    private var autoOn = false
    private var flashOn = false

    private var steadySince = 0L
    private var lastSignature = ""
    private var lastScannedSignature = ""
    private var hasTurnedPageSinceLastScan = true

    @Volatile
    private var latestLuminance = 128

    companion object {
        val pageTexts = mutableListOf<String>()
        val pageBitmaps = mutableListOf<Bitmap>()
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            btnOpenSettings.visibility = View.GONE
            startCamera()
        } else {
            btnOpenSettings.visibility = View.VISIBLE
            say(getString(R.string.err_camera_permission))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        statusText = findViewById(R.id.statusText)
        pagesCounter = findViewById(R.id.pagesCounter)
        btnAuto = findViewById(R.id.btnAuto)
        btnFlash = findViewById(R.id.btnFlash)
        btnScan = findViewById(R.id.btnScan)
        btnOpenSettings = findViewById(R.id.btnOpenSettings)

        TtsManager.init(this) {
            if (pageTexts.isEmpty()) {
                say(getString(R.string.say_ready))
            }
        }

        btnScan.setOnClickListener { scanNow() }

        findViewById<Button>(R.id.btnVoice).setOnClickListener {
            TtsManager.stop()
            startActivity(Intent(this, VoiceActivity::class.java))
        }

        btnOpenSettings.setOnClickListener {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        }

        btnAuto.setOnClickListener {
            autoOn = !autoOn
            btnAuto.text = getString(if (autoOn) R.string.auto_on else R.string.auto_off)
            btnAuto.contentDescription = getString(
                if (autoOn) R.string.cd_auto_on else R.string.cd_auto_off
            )
            if (autoOn) {
                hasTurnedPageSinceLastScan = true
                steadySince = 0L
            }
            say(getString(if (autoOn) R.string.say_auto_on else R.string.say_auto_off))
        }

        btnFlash.setOnClickListener {
            flashOn = !flashOn
            camera?.cameraControl?.enableTorch(flashOn)
            btnFlash.text = getString(if (flashOn) R.string.flash_on else R.string.flash_off)
            btnFlash.contentDescription = getString(
                if (flashOn) R.string.cd_flash_on else R.string.cd_flash_off
            )
            say(getString(if (flashOn) R.string.say_flash_on else R.string.say_flash_off))
        }

        updateCounter()
        checkCameraPermissionAndStart()
    }

    private fun checkCameraPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            btnOpenSettings.visibility = View.GONE
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun updateCounter() {
        val n = pageTexts.size
        pagesCounter.text = when (n) {
            0 -> getString(R.string.pages_zero)
            1 -> getString(R.string.pages_one)
            else -> getString(R.string.pages_many, n)
        }
    }

    private fun say(message: String) {
        runOnUiThread { statusText.text = message }
        TtsManager.speak(message, flush = true)
    }

    private fun setScanningState(active: Boolean) {
        scanning = active
        runOnUiThread {
            btnScan.isEnabled = !active
            btnScan.contentDescription = getString(
                if (active) R.string.cd_btn_scan_busy else R.string.cd_btn_scan
            )
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)

                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { proxy ->
                    watchForSteadyPage(proxy)
                }

                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                    analysis
                )
                camera?.cameraControl?.enableTorch(flashOn)
            } catch (e: Exception) {
                say(getString(R.string.err_camera_start))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun watchForSteadyPage(proxy: ImageProxy) {
        try {
            val buffer = proxy.planes[0].buffer
            val step = maxOf(1, buffer.remaining() / 400)
            val sb = StringBuilder()
            var sumLuma = 0
            var count = 0
            var i = 0
            while (i < buffer.remaining()) {
                val luma = buffer.get(i).toInt() and 0xFF
                sumLuma += luma
                count++
                sb.append(luma / 32)
                i += step
            }
            if (count > 0) {
                latestLuminance = sumLuma / count
            }

            if (!autoOn || scanning || TtsManager.isSpeakingOrPaused) {
                steadySince = 0L
                return
            }

            val signature = sb.toString()

            // Require significant visual change (page turn) since the last scanned page
            if (!hasTurnedPageSinceLastScan && lastScannedSignature.isNotEmpty()) {
                val diffFromLastScan = signatureDifference(signature, lastScannedSignature)
                if (diffFromLastScan > 0.25f) {
                    hasTurnedPageSinceLastScan = true
                } else {
                    steadySince = 0L
                    lastSignature = signature
                    return
                }
            }

            val now = System.currentTimeMillis()
            val sameAsPreviousFrame = signature.length == lastSignature.length &&
                signatureDifference(signature, lastSignature) < 0.10f

            if (sameAsPreviousFrame) {
                if (steadySince == 0L) steadySince = now
                if (now - steadySince > 1500) {
                    steadySince = 0L
                    lastScannedSignature = signature
                    hasTurnedPageSinceLastScan = false
                    runOnUiThread { scanNow() }
                }
            } else {
                steadySince = 0L
            }
            lastSignature = signature
        } finally {
            proxy.close()
        }
    }

    private fun signatureDifference(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty() || a.length != b.length) return 1.0f
        var diff = 0
        for (i in a.indices) {
            if (abs(a[i].code - b[i].code) > 1) diff++
        }
        return diff.toFloat() / a.length
    }

    private fun scanNow() {
        val capture = imageCapture ?: return
        if (scanning) return

        setScanningState(true)
        TtsManager.stop()
        runOnUiThread { statusText.text = getString(R.string.status_scanning) }

        val needsTorchForShot = flashOn || latestLuminance < 55
        if (needsTorchForShot) {
            camera?.cameraControl?.enableTorch(true)
        }

        val centerX = previewView.width / 2f
        val centerY = previewView.height / 2f
        if (centerX > 0f && centerY > 0f) {
            try {
                val point = previewView.meteringPointFactory.createPoint(centerX, centerY)
                val action = FocusMeteringAction.Builder(point)
                    .setAutoCancelDuration(2, TimeUnit.SECONDS)
                    .build()
                val focusFuture = camera?.cameraControl?.startFocusAndMetering(action)
                if (focusFuture != null) {
                    var captureTriggered = false
                    val triggerOnce = {
                        if (!captureTriggered) {
                            captureTriggered = true
                            takePictureNow(capture)
                        }
                    }
                    focusFuture.addListener({ triggerOnce() }, ContextCompat.getMainExecutor(this))
                    previewView.postDelayed({ triggerOnce() }, 1200)
                    return
                }
            } catch (e: Exception) {
                // Fall back to immediate capture
            }
        }

        takePictureNow(capture)
    }

    private fun takePictureNow(capture: ImageCapture) {
        try {
            capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val originalBitmap = imageToBitmap(image)
                    image.close()
                    camera?.cameraControl?.enableTorch(flashOn)

                    if (originalBitmap == null) {
                        finishScanWithError(getString(R.string.err_capture_failed))
                        return
                    }
                    val enhancedForOcr = prepareForOcr(originalBitmap)
                    recognize(enhancedForOcr, originalBitmap)
                }

                override fun onError(exception: ImageCaptureException) {
                    camera?.cameraControl?.enableTorch(flashOn)
                    finishScanWithError(getString(R.string.err_capture_failed))
                }
            })
        } catch (e: Exception) {
            camera?.cameraControl?.enableTorch(flashOn)
            finishScanWithError(getString(R.string.err_capture_failed))
        }
    }

    private fun imageToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val rotation = image.imageInfo.rotationDegrees
            val rotated = if (rotation == 0) {
                raw
            } else {
                val m = Matrix()
                m.postRotate(rotation.toFloat())
                val res = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                if (res != raw) raw.recycle()
                res
            }
            val longest = maxOf(rotated.width, rotated.height)
            if (longest > 2400) {
                val scale = 2400f / longest
                val scaled = Bitmap.createScaledBitmap(
                    rotated,
                    (rotated.width * scale).toInt(),
                    (rotated.height * scale).toInt(),
                    true
                )
                if (scaled != rotated) rotated.recycle()
                scaled
            } else {
                rotated
            }
        } catch (e: Exception) {
            null
        }
    }

    // Gentle contrast boost exclusively for OCR; keeps original color bitmap intact
    private fun prepareForOcr(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cm = ColorMatrix()
        val contrast = 1.18f
        val shift = (-0.5f * contrast + 0.5f) * 255f
        val cc = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, shift,
                0f, contrast, 0f, 0f, shift,
                0f, 0f, contrast, 0f, shift,
                0f, 0f, 0f, 1f, 0f
            )
        )
        cm.postConcat(cc)
        val paint = Paint()
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun recognize(ocrBitmap: Bitmap, originalBitmap: Bitmap) {
        val input = InputImage.fromBitmap(ocrBitmap, 0)
        recognizer.process(input)
            .addOnSuccessListener { result ->
                if (ocrBitmap != originalBitmap) ocrBitmap.recycle()
                handleText(result, originalBitmap)
            }
            .addOnFailureListener {
                if (ocrBitmap != originalBitmap) ocrBitmap.recycle()
                originalBitmap.recycle()
                finishScanWithError(getString(R.string.err_ocr_failed))
            }
    }

    private fun cleanBlockText(blocks: List<Text.TextBlock>): String {
        val sortedBlocks = blocks.sortedWith(
            compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 })
        )
        val paragraphs = sortedBlocks.mapNotNull { block ->
            val rawLines = block.lines
                .filter { it.text.isNotBlank() }
                .sortedBy { it.boundingBox?.top ?: 0 }
                .map { it.text.trim() }

            if (rawLines.isEmpty()) return@mapNotNull null

            val merged = StringBuilder()
            for (line in rawLines) {
                if (merged.isEmpty()) {
                    merged.append(line)
                } else if (merged.endsWith("-") && line.firstOrNull()?.isLowerCase() == true) {
                    merged.deleteCharAt(merged.length - 1)
                    merged.append(line)
                } else {
                    merged.append(" ").append(line)
                }
            }
            fixCommonMistakes(merged.toString())
        }
        return paragraphs.joinToString("\n\n")
    }

    private fun fixCommonMistakes(text: String): String {
        return text
            .replace("\u2019", "'")
            .replace(Regex("[ \\t]+"), " ")
            .trim()
    }

    private fun handleText(result: Text, originalBitmap: Bitmap) {
        val validBlocks = result.textBlocks.filter { it.boundingBox != null && it.text.isNotBlank() }
        val totalChars = validBlocks.sumOf { it.text.length }

        if (totalChars < 20) {
            originalBitmap.recycle()
            finishScanWithError(getString(R.string.err_no_text))
            return
        }

        val allLines = validBlocks.flatMap { it.lines }.filter { it.boundingBox != null }
        val gutterX = findGutter(allLines, originalBitmap.width)

        if (gutterX != null) {
            val leftBlocks = validBlocks.filter { centerX(it.boundingBox!!) < gutterX }
            val rightBlocks = validBlocks.filter { centerX(it.boundingBox!!) >= gutterX }
            val leftLineCount = leftBlocks.sumOf { it.lines.size }
            val rightLineCount = rightBlocks.sumOf { it.lines.size }

            if (leftLineCount >= 4 && rightLineCount >= 4) {
                lastLeft = cleanBlockText(leftBlocks)
                lastRight = cleanBlockText(rightBlocks)
                twoPages = true
                lastFull = "$lastLeft\n\n$lastRight"
                savePage(
                    getString(R.string.prefix_left_page) + lastLeft + "\n\n" +
                        getString(R.string.prefix_right_page) + lastRight,
                    originalBitmap
                )
                lastScannedSignature = lastSignature
                hasTurnedPageSinceLastScan = false
                setScanningState(false)
                readLast()
                return
            }
        }

        lastFull = cleanBlockText(validBlocks)
        lastLeft = lastFull
        lastRight = ""
        twoPages = false
        savePage(lastFull, originalBitmap)
        lastScannedSignature = lastSignature
        hasTurnedPageSinceLastScan = false
        setScanningState(false)
        readLast()
    }

    private fun savePage(text: String, bitmap: Bitmap) {
        pageTexts.add(text)
        val maxSide = 1600f
        val scale = maxSide / maxOf(bitmap.width, bitmap.height)
        val small = if (scale < 1f) {
            val scaled = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt(),
                (bitmap.height * scale).toInt(),
                true
            )
            if (scaled != bitmap) bitmap.recycle()
            scaled
        } else {
            bitmap
        }
        pageBitmaps.add(small)
        runOnUiThread { updateCounter() }
    }

    private fun centerX(rect: android.graphics.Rect): Float {
        return (rect.left + rect.right) / 2f
    }

    private fun findGutter(lines: List<Text.Line>, width: Int): Float? {
        val bins = 60
        val covered = BooleanArray(bins)
        for (line in lines) {
            val b = line.boundingBox!!
            val from = ((b.left.toFloat() / width) * bins).toInt().coerceIn(0, bins - 1)
            val to = ((b.right.toFloat() / width) * bins).toInt().coerceIn(0, bins - 1)
            for (i in from..to) covered[i] = true
        }
        var bestStart = -1
        var bestLen = 0
        var i = (bins * 0.35).toInt()
        val limit = (bins * 0.65).toInt()
        while (i < limit) {
            if (!covered[i]) {
                var j = i
                while (j < limit && !covered[j]) j++
                if (j - i > bestLen) {
                    bestLen = j - i
                    bestStart = i
                }
                i = j
            } else {
                i++
            }
        }
        return if (bestLen >= 2 && bestStart > 0) {
            ((bestStart + bestLen / 2).toFloat() / bins) * width
        } else {
            null
        }
    }

    private fun finishScanWithError(message: String) {
        setScanningState(false)
        say(message)
    }

    private fun readLast() {
        runOnUiThread {
            if (lastFull.isEmpty()) {
                say(getString(R.string.say_nothing_scanned))
                return@runOnUiThread
            }
            val count = pageTexts.size
            if (twoPages) {
                statusText.text = getString(R.string.status_saved_two, count)
                TtsManager.speak(getString(R.string.say_reading_left), flush = true)
                TtsManager.speak(lastLeft, flush = false)
                TtsManager.speak(getString(R.string.say_reading_right), flush = false)
                TtsManager.speak(lastRight, flush = false)
            } else {
                statusText.text = getString(R.string.status_saved_one, count)
                TtsManager.speak(getString(R.string.say_scanned), flush = true)
                TtsManager.speak(lastFull, flush = false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        TtsManager.applySettings()
        if (::pagesCounter.isInitialized) updateCounter()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            btnOpenSettings.visibility = View.GONE
            if (camera == null) startCamera()
        }
    }

    override fun onPause() {
        super.onPause()
        camera?.cameraControl?.enableTorch(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        recognizer.close()
        executor.shutdown()
        if (isFinishing) {
            TtsManager.shutdown()
        }
    }
}
