package com.example.convoscribe.transcribe

import java.io.File

interface TranscriptionEngine {
    /**
     * Transcribes a 16 kHz mono 16-bit PCM file. Returns one line per speech
     * segment, formatted as "[m:ss] text". [onProgress] receives status text.
     */
    suspend fun transcribe(pcmFile: File, onProgress: (String) -> Unit = {}): String
}
