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

    // All voices grouped by language, for example English or Tamil
    private var languages: List<String> = emptyList()
    private var byLanguage: Map<String, List<Voice>> = emptyMap()
    private var langIndex = 0
    private var voiceIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voice)

        status = findViewById(R.id.voiceStatus)
        val engine = MainActivity.tts

        val all: List<Voice> = try {
            engine?.voices?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }

        // Group by the language name. English first, then Tamil, then the rest.
        byLanguage = all.groupBy { it.locale.language }
            .mapValues { entry -> entry.value.sortedBy { it.name } }
        languages = byLanguage.keys.sortedWith(
            compareBy({ it != "en" }, { it != "ta" }, { Locale(it).displayLanguage })
        )

        // Start on the language of the voice in use
        val currentName = MainActivity.voiceName ?: engine?.voice?.name
        val currentVoice = all.firstOrNull { it.name == currentName }
        if (currentVoice != null) {
            langIndex = languages.indexOf(currentVoice.locale.language).coerceAtLeast(0)
            voiceIndex = (byLanguage[languages.getOrNull(langIndex)]
                ?.indexOfFirst { it.name == currentName } ?: 0).coerceAtLeast(0)
        }

        val seekSpeed = findViewById<SeekBar>(R.id.seekSpeed)
        val seekPitch = findViewById<SeekBar>(R.id.seekPitch)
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

        findViewById<Button>(R.id.btnNextLanguage).setOnClickListener { moveLanguage(1) }
        findViewById<Button>(R.id.btnPrevLanguage).setOnClickListener { moveLanguage(-1) }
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

        val tamil = if (languages.contains("ta")) "Tamil is available." else "Tamil voice is not installed on this phone."
        speak("Voice settings. ${languages.size} languages found. $tamil")
    }

    private fun speak(message: String) {
        status.text = message
        MainActivity.applyVoice()
        MainActivity.tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "v")
    }

    private fun currentVoices(): List<Voice> {
        val lang = languages.getOrNull(langIndex) ?: return emptyList()
        return byLanguage[lang] ?: emptyList()
    }

    private fun sampleText(language: String): String {
        return when (language) {
            "ta" -> "வணக்கம். இது என் குரல்."
            "hi" -> "नमस्ते। यह मेरी आवाज़ है।"
            else -> "Hello, this is how I sound."
        }
    }

    private fun moveLanguage(step: Int) {
        if (languages.isEmpty()) {
            speak("No languages were found on this phone.")
            return
        }
        langIndex = (langIndex + step + languages.size) % languages.size
        voiceIndex = 0
        val lang = languages[langIndex]
        val name = Locale(lang).getDisplayLanguage(Locale.ENGLISH)
        val count = currentVoices().size
        selectVoice("Language ${langIndex + 1} of ${languages.size}. $name, $count voices.")
    }

    private fun moveVoice(step: Int) {
        val list = currentVoices()
        if (list.isEmpty()) {
            speak("No voices are available for this language.")
            return
        }
        voiceIndex = (voiceIndex + step + list.size) % list.size
        selectVoice("")
    }

    // Sets the chosen voice and speaks a sample in that language
    private fun selectVoice(intro: String) {
        val list = currentVoices()
        if (list.isEmpty()) {
            speak(intro)
            return
        }
        val chosen = list[voiceIndex.coerceIn(0, list.size - 1)]
        MainActivity.voiceName = chosen.name
        val engine = MainActivity.tts ?: return
        engine.stop()
        engine.voice = chosen
        engine.setSpeechRate(MainActivity.speechRate)
        engine.setPitch(MainActivity.pitch)
        val lang = chosen.locale.language
        val langName = chosen.locale.getDisplayName(Locale.ENGLISH)
        val label = "Voice ${voiceIndex + 1} of ${list.size}. $langName."
        status.text = (if (intro.isNotEmpty()) "$intro " else "") + label
        if (intro.isNotEmpty()) {
            engine.speak(intro, TextToSpeech.QUEUE_FLUSH, null, "i")
            engine.speak(label, TextToSpeech.QUEUE_ADD, null, "l")
        } else {
            engine.speak(label, TextToSpeech.QUEUE_FLUSH, null, "l")
        }
        engine.speak(sampleText(lang), TextToSpeech.QUEUE_ADD, null, "s")
    }

    private fun test() {
        val list = currentVoices()
        val lang = if (list.isNotEmpty()) list[voiceIndex.coerceIn(0, list.size - 1)].locale.language else "en"
        status.text = "Testing voice"
        MainActivity.applyVoice()
        MainActivity.tts?.speak(sampleText(lang), TextToSpeech.QUEUE_FLUSH, null, "t")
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