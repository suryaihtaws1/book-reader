package com.example.bookreader

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
import android.graphics.Rect
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private lateinit var previewView: PreviewView
    private val executor = Executors.newSingleThreadExecutor()
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastText = ""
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
            speak("Book reader ready. Place the book under the camera.")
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
        val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        val w = image.width
        val h = image.height

        recognizer.process(image)
            .addOnSuccessListener { result ->
                handleResult(result.text, result.textBlocks.mapNotNull { it.boundingBox }, w, h)
            }
            .addOnCompleteListener {
                busy = false
                proxy.close()
            }
    }

    private fun handleResult(text: String, boxes: List<Rect>, w: Int, h: Int) {
        if (text.length < 30 || boxes.isEmpty()) {
            guide("I cannot see any text. Move the book closer or add light.")
            stableCount = 0
            return
        }
        val margin = 0.03f
        val left = boxes.minOf { it.left }
        val top = boxes.minOf { it.top }
        val right = boxes.maxOf { it.right }
        val bottom = boxes.maxOf { it.bottom }

        when {
            left < w * margin -> { guide("Move the book to the right."); stableCount = 0; return }
            right > w * (1 - margin) -> { guide("Move the book to the left."); stableCount = 0; return }
            top < h * margin -> { guide("Move the book down."); stableCount = 0; return }
            bottom > h * (1 - margin) -> { guide("Move the book up."); stableCount = 0; return }
        }

        if (text.take(40) == lastText.take(40)) stableCount++ else stableCount = 0
        lastText = text

        if (stableCount >= 3) {
            reading = true
            stableCount = 0
            runOnUiThread {
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "page")
            }
            previewView.postDelayed({ reading = false }, 4000)
        }
    }

    private fun guide(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastGuidance > 4000) {
            lastGuidance = now
            runOnUiThread { speak(message) }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (lastText.isNotEmpty()) tts.speak(lastText, TextToSpeech.QUEUE_FLUSH, null, "repeat")
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                tts.stop()
                reading = false
                lastText = ""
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