package com.example.convoscribe.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

fun fallbackTitle(createdAt: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    "Conversation, " + DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)
        .format(Instant.ofEpochMilli(createdAt).atZone(zone))

fun chooseTitle(current: String, edited: Boolean, suggested: String?): String =
    if (edited || suggested.isNullOrBlank()) current else suggested.trim()
