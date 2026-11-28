package com.example.bookreader

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.widget.Button
import android.widget.Switch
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

    private lateinit var tts: TextToSpeech
    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var switchAuto: Switch

    private val executor = Executors.newSingleThreadExecutor()
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var imageCapture: ImageCapture? = null

    private var lastLeft = ""
    private var lastRight = ""
    private var lastFull = ""
    private var twoPages = false

    private var voices: List<Voice> = emptyList()
    private var voiceIndex = 0
    private var speechRate = 1.0f
    private var pitch = 1.0f

    private var scanning = false
    private var steadySince = 0L
    private var lastSignature = ""
    private var lastAutoScan = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        statusText = findViewById(R.id.statusText)
        switchAuto = findViewById(R.id.switchAuto)
        tts = TextToSpeech(this, this)

        findViewById<Button>(R.id.btnScan).setOnClickListener { scanNow() }
        findViewById<Button>(R.id.btnRead).setOnClickListener { readLast() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopReading() }
        findViewById<Button>(R.id.btnVoice).setOnClickListener { nextVoice() }
        findViewById<Button>(R.id.btnSpeedUp).setOnClickListener { changeSpeed(0.15f) }
        findViewById<Button>(R.id.btnSpeedDown).setOnClickListener { changeSpeed(-0.15f) }
        findViewById<Button>(R.id.btnPitchUp).setOnClickListener { changePitch(0.15f) }
        findViewById<Button>(R.id.btnPitchDown).setOnClickListener { changePitch(-0.15f) }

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
            voices = try {
                tts.voices?.filter { it.locale.language == "en" && !it.isNetworkConnectionRequired }
                    ?.sortedBy { it.name } ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
            say("Book reader ready. Place the book under the camera, then touch Scan.")
        }
    }

    private fun say(message: String) {
        statusText.text = message
        tts.setSpeechRate(speechRate)
        tts.setPitch(pitch)
        tts.speak(message, TextToSpeech.QUEUE_FLUSH, null, "msg")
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
            provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis
            )
        }, ContextCompat.getMainExecutor(this))
    }

    // Automatic mode: compare a tiny brightness fingerprint of each frame.
    private fun watchForSteadyPage(proxy: ImageProxy) {
        try {
            if (!switchAuto.isChecked || scanning) return
            val plane = proxy.planes[0]
            val buffer = plane.buffer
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
        tts.stop()
        statusText.text = "Scanning"

        capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bitmap = imageToBitmap(image)
                image.close()
                if (bitmap == null) {
                    finishScan("I could not take the picture. Try again.")
                    return
                }
                recognize(bitmap)
            }

            override fun onError(exception: ImageCaptureException) {
                finishScan("I could not take the picture. Try again.")
            }
        })
    }

    private fun imageToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val rotation = image.imageInfo.rotationDegrees
            if (rotation == 0) raw else {
                val m = Matrix()
                m.postRotate(rotation.toFloat())
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun recognize(bitmap: Bitmap) {
        val input = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(input)
            .addOnSuccessListener { result -> handleText(result, bitmap.width) }
            .addOnFailureListener {
                finishScan("I could not read the text. Try again with more light.")
            }
    }

    private fun handleText(result: Text, width: Int) {
        val lines = result.textBlocks.flatMap { it.lines }
            .filter { it.boundingBox != null && it.text.isNotBlank() }

        if (lines.sumOf { it.text.length } < 20) {
            finishScan("I could not find text. Move the book closer or add light, then scan again.")
            return
        }

        val byTop = compareBy<Text.Line>({ it.boundingBox!!.top }, { it.boundingBox!!.left })
        val gutterX = findGutter(lines, width)

        if (gutterX != null) {
            val left = lines.filter { cx(it) < gutterX }.sortedWith(byTop)
            val right = lines.filter { cx(it) >= gutterX }.sortedWith(byTop)
            if (left.size >= 3 && right.size >= 3) {
                lastLeft = left.joinToString(" ") { it.text }
                lastRight = right.joinToString(" ") { it.text }
                twoPages = true
                lastFull = lastLeft + " " + lastRight
                scanning = false
                readLast()
                return
            }
        }

        lastFull = lines.sortedWith(byTop).joinToString(" ") { it.text }
        lastLeft = lastFull
        lastRight = ""
        twoPages = false
        scanning = false
        readLast()
    }

    private fun cx(line: Text.Line): Float {
        val b = line.boundingBox!!
        return (b.left + b.right) / 2f
    }

    // Look for the widest empty vertical strip in the middle of the picture.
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
        runOnUiThread { say(message) }
    }

    private fun readLast() {
        runOnUiThread {
            if (lastFull.isEmpty()) {
                say("Nothing scanned yet. Touch Scan.")
                return@runOnUiThread
            }
            tts.setSpeechRate(speechRate)
            tts.setPitch(pitch)
            if (twoPages) {
                statusText.text = "Reading the left page, then the right page"
                tts.speak("Reading the left page.", TextToSpeech.QUEUE_FLUSH, null, "a")
                tts.speak(lastLeft, TextToSpeech.QUEUE_ADD, null, "b")
                tts.speak("Reading the right page.", TextToSpeech.QUEUE_ADD, null, "c")
                tts.speak(lastRight, TextToSpeech.QUEUE_ADD, null, "d")
            } else {
                statusText.text = "Reading"
                tts.speak(lastFull, TextToSpeech.QUEUE_FLUSH, null, "page")
            }
        }
    }

    private fun stopReading() {
        tts.stop()
        statusText.text = "Stopped"
    }

    private fun nextVoice() {
        if (voices.isEmpty()) {
            say("No other voices are available on this phone.")
            return
        }
        voiceIndex = (voiceIndex + 1) % voices.size
        val v = voices[voiceIndex]
        tts.voice = v
        say("Voice ${voiceIndex + 1} of ${voices.size}. Hello, this is how I sound.")
    }

    private fun changeSpeed(delta: Float) {
        speechRate = (speechRate + delta).coerceIn(0.5f, 2.5f)
        say("Speed is now ${"%.1f".format(speechRate)}")
    }

    private fun changePitch(delta: Float) {
        pitch = (pitch + delta).coerceIn(0.5f, 2.0f)
        say("Pitch is now ${"%.1f".format(pitch)}")
    }

    override fun onDestroy() {
        tts.shutdown()
        super.onDestroy()
    }
}