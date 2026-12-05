package io.github.kotaooka.keiba

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object Jst {
    val ZONE: TimeZone = TimeZone.getTimeZone("Asia/Tokyo")

    fun format(pattern: String, d: Date = Date()): String =
        SimpleDateFormat(pattern, Locale.JAPAN).apply { timeZone = ZONE }.format(d)

    fun stamp(d: Date = Date()): String = format("yyyy-MM-dd HH:mm:ss", d)
}
