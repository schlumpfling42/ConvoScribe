package com.example.convoscribe.settings

import android.content.Context
import androidx.core.content.edit
import com.example.convoscribe.record.MicMode
import com.example.convoscribe.summary.OpenAiCompatEngine
import com.example.convoscribe.transcribe.DetectorSensitivity
import com.example.convoscribe.transcribe.NoiseFilterKind
import com.example.convoscribe.transcribe.SoundOptions
import com.example.convoscribe.transcribe.SpeechModel

/**
 * AI server settings. Everything is blank by default, so nothing leaves the
 * phone until the user enters a server: summaries are then made offline.
 */
class SettingsRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = prefs.getString(KEY_URL, "").orEmpty()
        set(v) = prefs.edit { putString(KEY_URL, v.trim().trimEnd('/')) }

    var model: String
        get() = prefs.getString(KEY_MODEL, "").orEmpty()
        set(v) = prefs.edit { putString(KEY_MODEL, v.trim()) }

    var apiKey: String?
        get() = prefs.getString(KEY_API_KEY, null)?.let(SecretBox::decrypt)
        set(v) {
            val key = v?.trim().orEmpty()
            prefs.edit {
                if (key.isEmpty()) remove(KEY_API_KEY) else putString(KEY_API_KEY, SecretBox.encrypt(key))
            }
        }

    var speechModel: SpeechModel
        get() = SpeechModel.fromId(prefs.getString(KEY_SPEECH_MODEL, null))
        set(v) = prefs.edit { putString(KEY_SPEECH_MODEL, v.id) }

    var micMode: MicMode
        get() = MicMode.fromId(prefs.getString(KEY_MIC_MODE, null))
        set(v) = prefs.edit { putString(KEY_MIC_MODE, v.id) }

    /** Run the noise filter live while recording (on by default). */
    var liveNoiseFilter: Boolean
        get() = prefs.getBoolean(KEY_LIVE_FILTER, true)
        set(v) = prefs.edit { putBoolean(KEY_LIVE_FILTER, v) }

    var noiseFilterKind: NoiseFilterKind
        get() = NoiseFilterKind.fromId(prefs.getString(KEY_NOISE_FILTER, null))
        set(v) = prefs.edit { putString(KEY_NOISE_FILTER, v.id) }

    var clarity: Boolean
        get() = prefs.getBoolean(KEY_CLARITY, false)
        set(v) = prefs.edit { putBoolean(KEY_CLARITY, v) }

    var echoRemoval: Boolean
        get() = prefs.getBoolean(KEY_ECHO, false)
        set(v) = prefs.edit { putBoolean(KEY_ECHO, v) }

    var noiseGate: Boolean
        get() = prefs.getBoolean(KEY_GATE, false)
        set(v) = prefs.edit { putBoolean(KEY_GATE, v) }

    /** Record from two microphones (stereo) and combine them, where the phone allows it. */
    var twoMics: Boolean
        get() = prefs.getBoolean(KEY_TWO_MICS, false)
        set(v) = prefs.edit { putBoolean(KEY_TWO_MICS, v) }

    val soundOptions: SoundOptions
        get() = SoundOptions(clarity = clarity, echoRemoval = echoRemoval, noiseGate = noiseGate)

    var detectorSensitivity: DetectorSensitivity
        get() = DetectorSensitivity.fromId(prefs.getString(KEY_DETECTOR, null))
        set(v) = prefs.edit { putString(KEY_DETECTOR, v.id) }

    /** The recording screen's "transcript + summary" toggle, remembered from the last recording. */
    var lastWantSummary: Boolean
        get() = prefs.getBoolean(KEY_LAST_WANT_SUMMARY, false)
        set(v) = prefs.edit { putBoolean(KEY_LAST_WANT_SUMMARY, v) }

    val isRemoteConfigured: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank()

    /** The AI summarizer, or null when no server is configured. */
    fun remoteEngine(): OpenAiCompatEngine? =
        if (isRemoteConfigured) OpenAiCompatEngine(baseUrl, apiKey, model) else null

    private companion object {
        const val KEY_URL = "base_url"
        const val KEY_MODEL = "model"
        const val KEY_SPEECH_MODEL = "speech_model"
        const val KEY_MIC_MODE = "mic_mode"
        const val KEY_DETECTOR = "detector_sensitivity"
        const val KEY_LIVE_FILTER = "live_noise_filter"
        const val KEY_NOISE_FILTER = "noise_filter"
        const val KEY_CLARITY = "clarity_boost"
        const val KEY_ECHO = "echo_removal"
        const val KEY_GATE = "noise_gate"
        const val KEY_TWO_MICS = "two_mics"
        const val KEY_API_KEY = "api_key_enc"
        const val KEY_LAST_WANT_SUMMARY = "last_want_summary"
    }
}
