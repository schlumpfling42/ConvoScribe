package com.example.convoscribe.record

import java.io.File

/** What the UI draws while recording: the last [LEVEL_BARS] bars (0..1) and whether voices are heard. */
data class LevelSnapshot(val bars: List<Float> = emptyList(), val hearingVoices: Boolean = false)

const val LEVEL_BARS = 32

/**
 * Maps the mic's raw dBFS level to a 0..1 bar height, tuned to show faint sound: -80 dBFS (or
 * lower) is empty, -20 dBFS (normal speech close by) and louder is full.
 */
fun levelToBar(dbfs: Float): Float = ((dbfs + 80f) / 60f).coerceIn(0f, 1f)

/** True when audio, after gain, is loud enough to be speech rather than room noise. */
fun isVoiceLike(gainedDbfs: Float): Boolean = gainedDbfs > -35f

private const val MIN_FREE_BYTES = 500L * 1024 * 1024

/** At least 500 MB free where the recordings go. */
fun freeSpaceOk(dir: File): Boolean = dir.usableSpace >= MIN_FREE_BYTES
