package com.example.ecolink.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date

/** How many midnights lie between a time and now. */
internal fun daysAgo(atMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    return ChronoUnit.DAYS.between(day(atMs), day(nowMs))
}

/** The time for today, "Yesterday" or a weekday for this week, and a date for everything older. */
@Composable
fun shortTime(atMs: Long): String {
    today()
    val context = LocalContext.current
    return if (daysAgo(atMs, System.currentTimeMillis()) == 0L) clockTime(context, atMs) else dayName(context, atMs)
}

/** 14:30 or 2:30 PM, as set in Android. */
fun clockTime(context: Context, atMs: Long): String = DateFormat.getTimeFormat(context).format(Date(atMs))

/** "Today", "Yesterday", a weekday or a date. */
fun dayName(context: Context, atMs: Long): String {
    val now = System.currentTimeMillis()
    return when (daysAgo(atMs, now)) {
        0L, 1L -> DateUtils.getRelativeTimeSpanString(atMs, now, DateUtils.DAY_IN_MILLIS).toString()
        in 2L..6L -> DateUtils.formatDateTime(context, atMs, DateUtils.FORMAT_SHOW_WEEKDAY)
        else -> DateUtils.formatDateTime(context, atMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }
}
