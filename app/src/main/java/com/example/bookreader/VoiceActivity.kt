package com.example.bookreader

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.OutputStream
import java.util.Locale

class VoiceActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private var voices: List<Voice> = emptyList()
    private var index = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voice)

        status = findViewById(R.id.voiceStatus)
        val engine = MainActivity.tts

        // Load every voice on this phone, English first
        voices = try {
            engine?.voices?.toList()
                ?.sortedWith(compareBy({ it.locale.language != "en" }, { it.locale.toString() }, { it.name }))
                ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }

        val current = MainActivity.voiceName ?: engine?.voice?.name
        index = voices.indexOfFirst { it.name == current }.coerceAtLeast(0)

        val seekSpeed = findViewById<SeekBar>(R.id.seekSpeed)
        val seekPitch = findViewById<SeekBar>(R.id.seekPitch)
        // Speed 0.5 to 2.5, pitch 0.5 to 2.0, in steps of 0.1
        seekSpeed.progress = ((MainActivity.speechRate - 0.5f) * 10).toInt().coerceIn(0, 20)
        seekPitch.progress = ((MainActivity.pitch - 0.5f) * 10).toInt().coerceIn(0, 15)

        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                MainActivity.speechRate = 0.5f + value / 10f
                status.text = "Speed ${"%.1f".format(MainActivity.speechRate)}"
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) { test() }
        })
        seekPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                MainActivity.pitch = 0.5f + value / 10f
                status.text = "Pitch ${"%.1f".format(MainActivity.pitch)}"
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) { test() }
        })

        findViewById<Button>(R.id.btnNextVoice).setOnClickListener { moveVoice(1) }
        findViewById<Button>(R.id.btnPrevVoice).setOnClickListener { moveVoice(-1) }
        findViewById<Button>(R.id.btnTest).setOnClickListener { test() }
        findViewById<Button>(R.id.btnSaveBook).setOnClickListener { saveBook() }
        findViewById<Button>(R.id.btnNewBook).setOnClickListener {
            MainActivity.pageTexts.clear()
            MainActivity.pageBitmaps.clear()
            speak("Started a new book. All pages cleared.")
        }
        findViewById<Button>(R.id.btnBack).setOnClickListener {
            MainActivity.tts?.stop()
            finish()
        }

        speak("Voice settings. There are ${voices.size} voices on this phone.")
    }

    private fun speak(message: String) {
        status.text = message
        MainActivity.applyVoice()
        MainActivity.tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "v")
    }

    private fun moveVoice(step: Int) {
        if (voices.isEmpty()) {
            speak("No other voices are available on this phone.")
            return
        }
        index = (index + step + voices.size) % voices.size
        val chosen = voices[index]
        MainActivity.voiceName = chosen.name
        val engine = MainActivity.tts ?: return
        engine.stop()
        // Setting the voice also sets its language, so we do not set the language again
        engine.voice = chosen
        engine.setSpeechRate(MainActivity.speechRate)
        engine.setPitch(MainActivity.pitch)
        val label = "Voice ${index + 1} of ${voices.size}. ${chosen.locale.displayName}. Hello, this is how I sound."
        status.text = label
        engine.speak(label, TextToSpeech.QUEUE_FLUSH, null, "voiceTest")
    }

    private fun test() {
        speak("This is how I sound at this speed and pitch.")
    }

    private fun saveBook() {
        if (MainActivity.pageTexts.isEmpty()) {
            speak("There are no scanned pages to save yet.")
            return
        }
        try {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date())
            writePdf("book_$stamp.pdf")
            writeText("book_$stamp.txt")
            speak("Saved. ${MainActivity.pageTexts.size} pages, as a PDF and a text file, in the Documents folder.")
        } catch (e: Exception) {
            speak("I could not save the book. ${e.message ?: ""}")
        }
    }

    private fun openOutput(name: String, mime: String): OutputStream {
        return if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/BookReader")
            }
            val uri = contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
                ?: throw Exception("No storage access")
            contentResolver.openOutputStream(uri) ?: throw Exception("No storage access")
        } else {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "BookReader")
            dir.mkdirs()
            File(dir, name).outputStream()
        }
    }

    private fun writeText(name: String) {
        openOutput(name, "text/plain").use { out ->
            val all = MainActivity.pageTexts.mapIndexed { i, t -> "Page ${i + 1}\n$t" }
                .joinToString("\n\n")
            out.write(all.toByteArray(Charsets.UTF_8))
        }
    }

    private fun writePdf(name: String) {
        val doc = PdfDocument()
        val pageW = 595
        val pageH = 842
        val textPaint = Paint().apply {
            color = Color.TRANSPARENT
            textSize = 10f
        }

        for (i in MainActivity.pageBitmaps.indices) {
            val info = PdfDocument.PageInfo.Builder(pageW, pageH, i + 1).create()
            val page = doc.startPage(info)
            val canvas = page.canvas
            val bmp = MainActivity.pageBitmaps[i]
            val scale = minOf(pageW.toFloat() / bmp.width, pageH.toFloat() / bmp.height)
            val w = bmp.width * scale
            val h = bmp.height * scale
            val left = (pageW - w) / 2f
            val top = (pageH - h) / 2f
            canvas.drawBitmap(
                Bitmap.createScaledBitmap(bmp, w.toInt(), h.toInt(), true),
                left, top, null
            )
            // Invisible text layer so the words can be searched and selected
            val words = MainActivity.pageTexts[i].split(" ")
            var x = 20f
            var y = 20f
            for (word in words) {
                val width = textPaint.measureText("$word ")
                if (x + width > pageW - 20f) {
                    x = 20f
                    y += 12f
                }
                if (y > pageH - 20f) break
                canvas.drawText("$word ", x, y, textPaint)
                x += width
            }
            doc.finishPage(page)
        }

        openOutput(name, "application/pdf").use { out -> doc.writeTo(out) }
        doc.close()
    }
}