package com.example.bookreader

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
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var pagesCounter: TextView
    private lateinit var btnAuto: Button
    private lateinit var btnFlash: Button

    private val executor = Executors.newSingleThreadExecutor()
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null

    private var lastLeft = ""
    private var lastRight = ""
    private var lastFull = ""
    private var twoPages = false

    private var scanning = false
    private var autoOn = false
    private var flashOn = false
    private var steadySince = 0L
    private var lastSignature = ""
    private var lastAutoScan = 0L

    companion object {
        var tts: TextToSpeech? = null
        var voiceName: String? = null
        var speechRate = 1.0f
        var pitch = 1.0f
        val pageTexts = mutableListOf<String>()
        val pageBitmaps = mutableListOf<Bitmap>()

        fun applyVoice() {
            val engine = tts ?: return
            engine.setSpeechRate(speechRate)
            engine.setPitch(pitch)
            val name = voiceName ?: return
            val v = engine.voices?.firstOrNull { it.name == name }
            if (v != null) engine.voice = v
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

        if (tts == null) tts = TextToSpeech(this, this)

        findViewById<Button>(R.id.btnScan).setOnClickListener { scanNow() }
        findViewById<Button>(R.id.btnVoice).setOnClickListener {
            tts?.stop()
            startActivity(Intent(this, VoiceActivity::class.java))
        }
        btnAuto.setOnClickListener {
            autoOn = !autoOn
            btnAuto.text = if (autoOn) "Auto on" else "Auto off"
            btnAuto.contentDescription =
                if (autoOn) "Automatic scanning, currently on. Touch to turn off."
                else "Automatic scanning, currently off. Touch to turn on."
            say(if (autoOn) "Automatic scanning is on. Hold the book steady." else "Automatic scanning is off.")
        }
        btnFlash.setOnClickListener {
            flashOn = !flashOn
            camera?.cameraControl?.enableTorch(flashOn)
            btnFlash.text = if (flashOn) "Flash on" else "Flash off"
            btnFlash.contentDescription =
                if (flashOn) "Flash light, currently on. Touch to turn off."
                else "Flash light, currently off. Touch to turn on."
            say(if (flashOn) "Flash on." else "Flash off.")
        }

        updateCounter()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)
        }
    }

    private fun updateCounter() {
        val n = pageTexts.size
        pagesCounter.text = if (n == 1) "1 page" else "$n pages"
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.ENGLISH
            applyVoice()
            say("Book reader ready. Place the book under the camera, then touch Scan.")
        }
    }

    private fun say(message: String) {
        runOnUiThread { statusText.text = message }
        applyVoice()
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "msg")
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            say("Camera permission is needed to read books.")
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { proxy -> watchForSteadyPage(proxy) }

            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis
            )
            if (flashOn) camera?.cameraControl?.enableTorch(true)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun watchForSteadyPage(proxy: ImageProxy) {
        try {
            if (!autoOn || scanning) return
            val buffer = proxy.planes[0].buffer
            val step = maxOf(1, buffer.remaining() / 400)
            val sb = StringBuilder()
            var i = 0
            while (i < buffer.remaining()) {
                sb.append((buffer.get(i).toInt() and 0xFF) / 32)
                i += step
            }
            val signature = sb.toString()
            val now = System.currentTimeMillis()
            val same = signature.length == lastSignature.length &&
                signature.indices.count { signature[it] == lastSignature[it] } > signature.length * 0.9
            if (same) {
                if (steadySince == 0L) steadySince = now
                if (now - steadySince > 1500 && now - lastAutoScan > 8000) {
                    lastAutoScan = now
                    steadySince = 0L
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

    private fun scanNow() {
        val capture = imageCapture ?: return
        if (scanning) return
        scanning = true
        tts?.stop()
        runOnUiThread { statusText.text = "Scanning. Hold still." }

        // Torch is on for the shot if the Flash icon is on, or if the page is dark
        camera?.cameraControl?.enableTorch(true)

        try {
            val point = previewView.meteringPointFactory.createPoint(
                previewView.width / 2f, previewView.height / 2f
            )
            camera?.cameraControl?.startFocusAndMetering(
                FocusMeteringAction.Builder(point).build()
            )
        } catch (e: Exception) { }

        previewView.postDelayed({
            capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bitmap = imageToBitmap(image)
                    image.close()
                    camera?.cameraControl?.enableTorch(flashOn)
                    if (bitmap == null) {
                        finishScan("I could not take the picture. Try again.")
                        return
                    }
                    recognize(sharpen(bitmap))
                }

                override fun onError(exception: ImageCaptureException) {
                    camera?.cameraControl?.enableTorch(flashOn)
                    finishScan("I could not take the picture. Try again.")
                }
            })
        }, 700)
    }

    private fun imageToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val rotation = image.imageInfo.rotationDegrees
            val rotated = if (rotation == 0) raw else {
                val m = Matrix()
                m.postRotate(rotation.toFloat())
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            }
            val longest = maxOf(rotated.width, rotated.height)
            if (longest > 2400) {
                val scale = 2400f / longest
                Bitmap.createScaledBitmap(
                    rotated, (rotated.width * scale).toInt(), (rotated.height * scale).toInt(), true
                )
            } else rotated
        } catch (e: Exception) {
            null
        }
    }

    private fun sharpen(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cm = ColorMatrix()
        cm.setSaturation(0f)
        val contrast = 1.4f
        val shift = (-0.5f * contrast + 0.5f) * 255f
        val cc = ColorMatrix(floatArrayOf(
            contrast, 0f, 0f, 0f, shift,
            0f, contrast, 0f, 0f, shift,
            0f, 0f, contrast, 0f, shift,
            0f, 0f, 0f, 1f, 0f
        ))
        cm.postConcat(cc)
        val paint = Paint()
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun recognize(bitmap: Bitmap) {
        val input = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(input)
            .addOnSuccessListener { result -> handleText(result, bitmap) }
            .addOnFailureListener {
                finishScan("I could not read the text. Try again with more light.")
            }
    }

    private fun fixCommonMistakes(text: String): String {
        return text
            .replace("\u2019", "'")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("(?<=[a-z])\\|(?=[a-z])"), "l")
            .replace(Regex("\\b0(?=[a-z]{2,})"), "o")
            .trim()
    }

    private fun handleText(result: Text, bitmap: Bitmap) {
        val lines = result.textBlocks.flatMap { it.lines }
            .filter { it.boundingBox != null && it.text.isNotBlank() }

        if (lines.sumOf { it.text.length } < 20) {
            finishScan("I could not find text. Move the book closer or add light, then scan again.")
            return
        }

        val byTop = compareBy<Text.Line>({ it.boundingBox!!.top }, { it.boundingBox!!.left })
        val gutterX = findGutter(lines, bitmap.width)

        if (gutterX != null) {
            val left = lines.filter { cx(it) < gutterX }.sortedWith(byTop)
            val right = lines.filter { cx(it) >= gutterX }.sortedWith(byTop)
            if (left.size >= 3 && right.size >= 3) {
                lastLeft = fixCommonMistakes(left.joinToString(" ") { it.text })
                lastRight = fixCommonMistakes(right.joinToString(" ") { it.text })
                twoPages = true
                lastFull = lastLeft + " " + lastRight
                savePage("Left page. " + lastLeft + "\n\nRight page. " + lastRight, bitmap)
                scanning = false
                readLast()
                return
            }
        }

        lastFull = fixCommonMistakes(lines.sortedWith(byTop).joinToString(" ") { it.text })
        lastLeft = lastFull
        lastRight = ""
        twoPages = false
        savePage(lastFull, bitmap)
        scanning = false
        readLast()
    }

    private fun savePage(text: String, bitmap: Bitmap) {
        pageTexts.add(text)
        val maxSide = 1600f
        val scale = maxSide / maxOf(bitmap.width, bitmap.height)
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true
            )
        } else bitmap
        pageBitmaps.add(small)
        runOnUiThread { updateCounter() }
    }

    private fun cx(line: Text.Line): Float {
        val b = line.boundingBox!!
        return (b.left + b.right) / 2f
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
        var i = (bins * 0.3).toInt()
        val limit = (bins * 0.7).toInt()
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
        } else null
    }

    private fun finishScan(message: String) {
        scanning = false
        say(message)
    }

    private fun readLast() {
        runOnUiThread {
            if (lastFull.isEmpty()) {
                say("Nothing scanned yet. Touch Scan.")
                return@runOnUiThread
            }
            val engine = tts ?: return@runOnUiThread
            applyVoice()
            val count = pageTexts.size
            if (twoPages) {
                statusText.text = "Page $count saved. Reading the left page, then the right page."
                engine.speak("Scanned. Reading the left page.", TextToSpeech.QUEUE_FLUSH, null, "a")
                engine.speak(lastLeft, TextToSpeech.QUEUE_ADD, null, "b")
                engine.speak("Reading the right page.", TextToSpeech.QUEUE_ADD, null, "c")
                engine.speak(lastRight, TextToSpeech.QUEUE_ADD, null, "d")
            } else {
                statusText.text = "Page $count saved. Reading."
                engine.speak("Scanned.", TextToSpeech.QUEUE_FLUSH, null, "a")
                engine.speak(lastFull, TextToSpeech.QUEUE_ADD, null, "page")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyVoice()
        if (::pagesCounter.isInitialized) updateCounter()
    }
}