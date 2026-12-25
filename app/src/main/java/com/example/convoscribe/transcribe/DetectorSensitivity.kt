package com.example.convoscribe.transcribe

/**
 * How sure the speech detector must be that a stretch of audio is speech before it is
 * transcribed. Lower thresholds pass fainter speech; the noise filter and the speech model
 * then sort out what is really words. Values benchmarked on room, faint-voice and TV clips
 * (see docs/handoff-speech-pipeline.md).
 */
enum class DetectorSensitivity(val id: String, val label: String, val description: String, val threshold: Float) {
    STANDARD("standard", "Standard", "Only clear speech. The setting before December 2026.", 0.35f),
    HIGH("high", "High", "Quieter voices too.", 0.15f),
    VERY_HIGH("very_high", "Very high", "Faint and distant voices.", 0.04f),
    MAXIMUM("maximum", "Maximum", "Even fainter sound.", 0.01f),
    EVERYTHING("everything", "Everything", "No detector: all sound goes to the speech model.", 0f);

    companion object {
        val DEFAULT = VERY_HIGH
        fun fromId(id: String?): DetectorSensitivity = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}
