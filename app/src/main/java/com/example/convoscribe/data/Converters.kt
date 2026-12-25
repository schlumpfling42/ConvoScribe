package com.example.convoscribe.data

import androidx.room.TypeConverter

class Converters {
    @TypeConverter fun longsToString(v: List<Long>): String = v.joinToString(",")
    @TypeConverter fun stringToLongs(s: String): List<Long> =
        if (s.isBlank()) emptyList() else s.split(",").mapNotNull { it.trim().toLongOrNull() }
    @TypeConverter fun statusToString(s: Status): String = s.name
    @TypeConverter fun stringToStatus(s: String): Status = Status.valueOf(s)
}
