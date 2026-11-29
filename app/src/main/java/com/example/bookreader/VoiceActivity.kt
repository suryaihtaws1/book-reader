package com.surya.bookreader

import android.content.ContentValues
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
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
import java.text.SimpleDateFormat
import java.util.Date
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

    private var ignoreNextLangSelection = true
    private var ignoreNextVoiceSelection = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voice)

        status = findViewById(R.id.voiceStatus)
        spinnerLanguage = findViewById(R.id.spinnerLanguage)
        spinnerVoice = findViewById(R.id.spinnerVoice)
        seekSpeed = findViewById(R.id.seekSpeed)
        seekPitch = findViewById(R.id.seekPitch)

        TtsManager.init(this)

        val all = TtsManager.getVoices()
        byLanguage = all.groupBy { it.locale.language }
            .mapValues { entry -> entry.value.sortedBy { it.name } }

        languages = byLanguage.keys.sortedWith(
            compareBy({ it != "en" }, { it != "ta" }, {
                Locale(it).getDisplayLanguage(Locale.ENGLISH)
            })
        )

        val languageNames = languages.map {
            Locale(it).getDisplayLanguage(Locale.ENGLISH)
        }
        spinnerLanguage.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            languageNames
        )

        val currentName = TtsManager.voiceName ?: TtsManager.getCurrentVoice()?.name
        val currentVoice = all.firstOrNull { it.name == currentName }
        var startLang = 0
        if (currentVoice != null) {
            startLang = languages.indexOf(currentVoice.locale.language).coerceAtLeast(0)
        }

        ignoreNextLangSelection = true
        spinnerLanguage.setSelection(startLang, false)
        fillVoices(startLang, currentName)

        spinnerLanguage.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (ignoreNextLangSelection) {
                    ignoreNextLangSelection = false
                    return
                }
                ignoreNextVoiceSelection = true
                fillVoices(pos, null)
                chooseVoice(0, playSample = true)
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        spinnerVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (ignoreNextVoiceSelection) {
                    ignoreNextVoiceSelection = false
                    return
                }
                chooseVoice(pos, playSample = true)
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        seekSpeed.progress = ((TtsManager.speechRate - 0.5f) * 10).toInt().coerceIn(0, 20)
        seekPitch.progress = ((TtsManager.pitch - 0.5f) * 10).toInt().coerceIn(0, 15)

        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                val newRate = 0.5f + value / 10f
                TtsManager.saveSettings(this@VoiceActivity, newRate = newRate)
                if (fromUser) {
                    status.text = getString(R.string.label_speed_val, newRate)
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {
                example()
            }
        })

        seekPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                val newPitch = 0.5f + value / 10f
                TtsManager.saveSettings(this@VoiceActivity, newPitch = newPitch)
                if (fromUser) {
                    status.text = getString(R.string.label_pitch_val, newPitch)
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {
                example()
            }
        })

        findViewById<Button>(R.id.btnListen).setOnClickListener { example() }

        findViewById<Button>(R.id.btnReset).setOnClickListener {
            TtsManager.saveSettings(this, newRate = 1.0f, newPitch = 1.0f)
            seekSpeed.progress = 5
            seekPitch.progress = 5
            speak(getString(R.string.say_reset_done))
        }

        findViewById<Button>(R.id.btnSaveBook).setOnClickListener {
            saveBook()
        }

        findViewById<Button>(R.id.btnNewBook).setOnClickListener {
            MainActivity.pageTexts.clear()
            MainActivity.pageBitmaps.forEach { if (!it.isRecycled) it.recycle() }
            MainActivity.pageBitmaps.clear()
            speak(getString(R.string.say_new_book))
        }

        findViewById<Button>(R.id.btnBack).setOnClickListener {
            TtsManager.stop()
            finish()
        }

        val tamilMsg = getString(
            if (languages.contains("ta")) R.string.tamil_available else R.string.tamil_missing
        )
        speak(getString(R.string.say_voice_summary, languages.size, tamilMsg))
    }

    private fun fillVoices(langPos: Int, selectName: String?) {
        val lang = languages.getOrNull(langPos)
        currentVoices = if (lang != null) byLanguage[lang] ?: emptyList() else emptyList()

        val names = currentVoices.mapIndexed { i, v ->
            getString(R.string.voice_item_format, i + 1, v.locale.getDisplayName(Locale.ENGLISH))
        }
        spinnerVoice.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            names
        )

        if (selectName != null) {
            val idx = currentVoices.indexOfFirst { it.name == selectName }
            if (idx >= 0) {
                ignoreNextVoiceSelection = true
                spinnerVoice.setSelection(idx, false)
            }
        }
    }

    private fun chooseVoice(pos: Int, playSample: Boolean) {
        if (currentVoices.isEmpty()) return
        val chosen = currentVoices[pos.coerceIn(0, currentVoices.size - 1)]
        TtsManager.setVoice(chosen)
        TtsManager.saveSettings(this, newVoiceName = chosen.name)
        if (playSample) example()
    }

    private fun sampleText(language: String): String {
        return when (language) {
            "ta" -> getString(R.string.sample_ta)
            "hi" -> getString(R.string.sample_hi)
            else -> getString(R.string.sample_en)
        }
    }

    private fun example() {
        val pos = spinnerVoice.selectedItemPosition.coerceAtLeast(0)
        val lang = if (currentVoices.isNotEmpty()) {
            currentVoices[pos.coerceIn(0, currentVoices.size - 1)].locale.language
        } else {
            "en"
        }
        status.text = getString(R.string.status_playing_example)
        TtsManager.speak(sampleText(lang), flush = true)
    }

    private fun speak(message: String) {
        status.text = message
        TtsManager.speak(message, flush = true)
    }

    private fun saveBook() {
        if (MainActivity.pageTexts.isEmpty()) {
            speak(getString(R.string.err_no_pages_to_save))
            return
        }
        try {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            writePdf("book_$stamp.pdf")
            writeText("book_$stamp.txt")
            speak(getString(R.string.say_book_saved, MainActivity.pageTexts.size))
        } catch (e: Exception) {
            speak(getString(R.string.err_save_failed, e.message ?: ""))
        }
    }

    private fun openOutput(name: String, mime: String): OutputStream {
        return if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOCUMENTS + "/BookReader"
                )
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
        val all = MainActivity.pageTexts
            .mapIndexed { i, t -> "Page ${i + 1}\n$t" }
            .joinToString("\n\n")
        openOutput(name, "text/plain").use { out ->
            out.write(all.toByteArray(Charsets.UTF_8))
        }
    }

    private fun writePdf(name: String) {
        val doc = PdfDocument()
        try {
            val pageW = 595
            val pageH = 842
            val textPaint = Paint().apply {
                color = Color.argb(1, 0, 0, 0)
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
                val destRect = android.graphics.RectF(left, top, left + w, top + h)

                canvas.drawBitmap(bmp, null, destRect, null)

                val words = MainActivity.pageTexts[i].split(" ")
                var x = 20f
                var y = 20f
                for (word in words) {
                    val width = textPaint.measureText("$word ")
                    if (x + width > pageW - 20f) {
                        x = 20f
                        y += 12f
                        if (y > pageH - 20f) break
                    }
                    canvas.drawText("$word ", x, y, textPaint)
                    x += width
                }
                doc.finishPage(page)
            }
            openOutput(name, "application/pdf").use { out -> doc.writeTo(out) }
        } finally {
            doc.close()
        }
    }
}
