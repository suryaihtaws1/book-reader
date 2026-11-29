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
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.OutputStream
import java.util.Locale

class VoiceActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var spinnerLanguage: Spinner
    private lateinit var spinnerVoice: Spinner
    private lateinit var seekSpeed: SeekBar
    private lateinit var seekPitch: SeekBar

    private var languages: List<String> = emptyList()
    private var byLanguage: Map<String, List<Voice>> = emptyMap()
    private var currentVoices: List<Voice> = emptyList()
    private var ready = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voice)

        status = findViewById(R.id.voiceStatus)
        spinnerLanguage = findViewById(R.id.spinnerLanguage)
        spinnerVoice = findViewById(R.id.spinnerVoice)
        seekSpeed = findViewById(R.id.seekSpeed)
        seekPitch = findViewById(R.id.seekPitch)

        val engine = MainActivity.tts
        val all: List<Voice> = try {
            engine?.voices?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }

        byLanguage = all.groupBy { it.locale.language }
            .mapValues { entry -> entry.value.sortedBy { it.name } }
        languages = byLanguage.keys.sortedWith(
            compareBy({ it != "en" }, { it != "ta" }, { Locale(it).getDisplayLanguage(Locale.ENGLISH) })
        )

        val languageNames = languages.map { Locale(it).getDisplayLanguage(Locale.ENGLISH) }
        spinnerLanguage.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, languageNames
        )

        // Find the language and voice in use
        val currentName = MainActivity.voiceName ?: engine?.voice?.name
        val currentVoice = all.firstOrNull { it.name == currentName }
        var startLang = 0
        if (currentVoice != null) {
            startLang = languages.indexOf(currentVoice.locale.language).coerceAtLeast(0)
        }
        spinnerLanguage.setSelection(startLang, false)
        fillVoices(startLang, currentName)

        spinnerLanguage.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (!ready) return
                fillVoices(pos, null)
                chooseVoice(0, true)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        spinnerVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (!ready) return
                chooseVoice(pos, true)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        seekSpeed.progress = ((MainActivity.speechRate - 0.5f) * 10).toInt().coerceIn(0, 20)
        seekPitch.progress = ((MainActivity.pitch - 0.5f) * 10).toInt().coerceIn(0, 15)

        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                MainActivity.speechRate = 0.5f + value / 10f
                if (fromUser) status.text = "Speech rate ${"%.1f".format(MainActivity.speechRate)}"
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) { example() }
        })
        seekPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                MainActivity.pitch = 0.5f + value / 10f
                if (fromUser) status.text = "Pitch ${"%.1f".format(MainActivity.pitch)}"
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) { example() }
        })

        findViewById<Button>(R.id.btnListen).setOnClickListener { example() }
        findViewById<Button>(R.id.btnReset).setOnClickListener {
            MainActivity.speechRate = 1.0f
            MainActivity.pitch = 1.0f
            seekSpeed.progress = 5
            seekPitch.progress = 5
            speak("Speech rate and pitch are back to normal.")
        }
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

        ready = true
        val tamil = if (languages.contains("ta")) "Tamil is available." else "Tamil voice is not installed on this phone."
        speak("Text to speech output. ${languages.size} languages found. $tamil")
    }

    private fun fillVoices(langPos: Int, selectName: String?) {
        val lang = languages.getOrNull(langPos)
        currentVoices = if (lang != null) byLanguage[lang] ?: emptyList() else emptyList()
        val names = currentVoices.mapIndexed { i, v ->
            "Voice ${i + 1}, ${v.locale.getDisplayName(Locale.ENGLISH)}"
        }
        spinnerVoice.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, names
        )
        if (selectName != null) {
            val idx = currentVoices.indexOfFirst { it.name == selectName }
            if (idx >= 0) spinnerVoice.setSelection(idx, false)
        }
    }

    private fun chooseVoice(pos: Int, sample: Boolean) {
        if (currentVoices.isEmpty()) return
        val chosen = currentVoices[pos.coerceIn(0, currentVoices.size - 1)]
        MainActivity.voiceName = chosen.name
        val engine = MainActivity.tts ?: return
        engine.stop()
        engine.voice = chosen
        engine.setSpeechRate(MainActivity.speechRate)
        engine.setPitch(MainActivity.pitch)
        if (sample) example()
    }

    private fun sampleText(language: String): String {
        return when (language) {
            "ta" -> "\u0bb5\u0ba3\u0b95\u0bcd\u0b95\u0bae\u0bcd. \u0b87\u0ba4\u0bc1 \u0b8e\u0ba9\u0bcd \u0b95\u0bc1\u0bb0\u0bb2\u0bcd."
            "hi" -> "\u0928\u092e\u0938\u094d\u0924\u0947\u0964 \u092f\u0939 \u092e\u0947\u0930\u0940 \u0906\u0935\u093e\u091c\u093c \u0939\u0948\u0964"
            else -> "Hello, this is how I sound."
        }
    }

    private fun example() {
        val pos = spinnerVoice.selectedItemPosition.coerceAtLeast(0)
        val lang = if (currentVoices.isNotEmpty())
            currentVoices[pos.coerceIn(0, currentVoices.size - 1)].locale.language else "en"
        status.text = "Playing an example"
        MainActivity.applyVoice()
        MainActivity.tts?.speak(sampleText(lang), TextToSpeech.QUEUE_FLUSH, null, "ex")
    }

    private fun speak(message: String) {
        status.text = message
        MainActivity.applyVoice()
        MainActivity.tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "v")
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