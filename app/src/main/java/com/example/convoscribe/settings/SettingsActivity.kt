package com.example.convoscribe.settings

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.convoscribe.R
import com.example.convoscribe.summary.OpenAiCompatEngine
import com.example.convoscribe.ui.padForSystemBars
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class SettingsActivity : AppCompatActivity() {

    private val repo by lazy { SettingsRepository(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<android.view.View>(R.id.root).padForSystemBars()

        val urlField = findViewById<EditText>(R.id.etBaseUrl)
        val keyField = findViewById<EditText>(R.id.etApiKey)
        val modelField = findViewById<EditText>(R.id.etModel)
        val status = findViewById<TextView>(R.id.tvStatus)
        val btnTest = findViewById<Button>(R.id.btnTest)

        if (savedInstanceState == null) {
            urlField.setText(repo.baseUrl)
            keyField.setText(repo.apiKey.orEmpty())
            modelField.setText(repo.model)
        }

        btnTest.setOnClickListener {
            val url = urlField.text.toString().trim().trimEnd('/')
            val model = modelField.text.toString().trim()
            validate(url, model)?.let { status.text = it; return@setOnClickListener }

            // Tests what is typed right now, not what was saved before.
            val engine = OpenAiCompatEngine(url, keyField.text.toString().trim(), model)
            status.text = "Testing…"
            btnTest.isEnabled = false
            lifecycleScope.launch {
                status.text = engine.testConnection()   // runs on IO, result back on the main thread
                btnTest.isEnabled = true
            }
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            val url = urlField.text.toString().trim()
            val model = modelField.text.toString().trim()
            if (url.isNotEmpty() || model.isNotEmpty()) {
                validate(url, model)?.let { status.text = it; return@setOnClickListener }
            }
            repo.baseUrl = url
            repo.model = model
            repo.apiKey = keyField.text.toString()
            finish()
        }

        findViewById<Button>(R.id.btnClear).setOnClickListener {
            urlField.setText("")
            keyField.setText("")
            modelField.setText("")
            status.text = "Cleared. Tap Save to keep summaries fully offline."
        }
    }

    /** Returns an error message, or null when the input is usable. */
    private fun validate(url: String, model: String): String? = when {
        url.isEmpty() -> "Enter the server's base URL, e.g. https://api.openai.com/v1"
        url.toHttpUrlOrNull() == null -> "That URL isn't valid. It must start with http:// or https://"
        model.isEmpty() -> "Enter a model name, e.g. gpt-4o-mini or llama3.1"
        else -> null
    }
}
