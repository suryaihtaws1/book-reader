package com.example.bookreader

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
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

    private lateinit var tts: TextToSpeech
    private lateinit var previewView: PreviewView
    private val executor = Executors.newSingleThreadExecutor()
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastSignature = ""
    private var lastFullText = ""
    private var stableCount = 0
    private var busy = false
    private var reading = false
    private var lastGuidance = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        previewView = findViewById(R.id.previewView)
        tts = TextToSpeech(this, this)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.ENGLISH
            speak("Book reader ready. Open the book under the camera.")
        }
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "msg")
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            speak("Camera permission is needed to read books.")
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { proxy -> analyze(proxy) }

            provider.unbindAll()
            provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
            )
        }, ContextCompat.getMainExecutor(this))
    }

    @androidx.camera.core.ExperimentalGetImage
    private fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (media == null || busy || reading) {
            proxy.close()
            return
        }
        busy = true
        val rotation = proxy.imageInfo.rotationDegrees
        val image = InputImage.fromMediaImage(media, rotation)
        // After rotation, the upright width and height
        val w = if (rotation == 90 || rotation == 270) media.height else media.width
        val h = if (rotation == 90 || rotation == 270) media.width else media.height

        recognizer.process(image)
            .addOnSuccessListener { result -> handleResult(result, w, h) }
            .addOnCompleteListener {
                busy = false
                proxy.close()
            }
    }

    private fun handleResult(result: Text, w: Int, h: Int) {
        val lines = result.textBlocks.flatMap { it.lines }
            .filter { it.boundingBox != null && it.text.isNotBlank() }

        val totalChars = lines.sumOf { it.text.length }
        if (totalChars < 25) {
            guide("I cannot see enough text. Move the book closer, or add more light.")
            stableCount = 0
            return
        }

        // Warn only if many lines are cut off at the edges
        val edge = 0.01f
        val cut = lines.count {
            val b = it.boundingBox!!
            b.top < h * edge || b.bottom > h * (1 - edge)
        }
        if (cut > lines.size * 0.4) {
            guide("The page is cut off at the top or bottom. Move the book away a little.")
            stableCount = 0
            return
        }

        val spoken = buildPageText(lines, w)

        val signature = spoken.fullText.filter { it.isLetterOrDigit() }.take(60)
        if (signature == lastSignature) stableCount++ else stableCount = 0
        lastSignature = signature

        if (stableCount >= 2) {
            stableCount = 0
            reading = true
            lastFullText = spoken.fullText
            runOnUiThread {
                if (spoken.twoPages) {
                    tts.speak("Reading the left page.", TextToSpeech.QUEUE_FLUSH, null, "intro")
                    tts.speak(spoken.left, TextToSpeech.QUEUE_ADD, null, "left")
                    tts.speak("Reading the right page.", TextToSpeech.QUEUE_ADD, null, "mid")
                    tts.speak(spoken.right, TextToSpeech.QUEUE_ADD, null, "right")
                } else {
                    tts.speak(spoken.fullText, TextToSpeech.QUEUE_FLUSH, null, "page")
                }
            }
            previewView.postDelayed({ reading = false }, 6000)
        }
    }

    private data class PageText(
        val twoPages: Boolean,
        val left: String,
        val right: String,
        val fullText: String
    )

    private fun buildPageText(lines: List<Text.Line>, w: Int): PageText {
        // Find the widest empty vertical strip near the middle: the book gutter
        val bins = 60
        val covered = BooleanArray(bins)
        for (line in lines) {
            val b = line.boundingBox!!
            val from = ((b.left.toFloat() / w) * bins).toInt().coerceIn(0, bins - 1)
            val to = ((b.right.toFloat() / w) * bins).toInt().coerceIn(0, bins - 1)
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

        val sortTopToBottom = compareBy<Text.Line>({ it.boundingBox!!.top }, { it.boundingBox!!.left })

        if (bestLen >= 2 && bestStart > 0) {
            val gutterX = ((bestStart + bestLen / 2).toFloat() / bins) * w
            val leftLines = lines.filter { centerX(it) < gutterX }.sortedWith(sortTopToBottom)
            val rightLines = lines.filter { centerX(it) >= gutterX }.sortedWith(sortTopToBottom)
            if (leftLines.size >= 3 && rightLines.size >= 3) {
                val left = leftLines.joinToString(" ") { it.text }
                val right = rightLines.joinToString(" ") { it.text }
                return PageText(true, left, right, "$left $right")
            }
        }

        val all = lines.sortedWith(sortTopToBottom).joinToString(" ") { it.text }
        return PageText(false, all, "", all)
    }

    private fun centerX(line: Text.Line): Float {
        val b: Rect = line.boundingBox!!
        return (b.left + b.right) / 2f
    }

    private fun guide(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastGuidance > 5000) {
            lastGuidance = now
            runOnUiThread { speak(message) }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (lastFullText.isNotEmpty()) {
                    tts.speak(lastFullText, TextToSpeech.QUEUE_FLUSH, null, "repeat")
                }
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                tts.stop()
                reading = false
                lastSignature = ""
                lastFullText = ""
                stableCount = 0
                speak("Ready for the next page.")
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onDestroy() {
        tts.shutdown()
        super.onDestroy()
    }
}