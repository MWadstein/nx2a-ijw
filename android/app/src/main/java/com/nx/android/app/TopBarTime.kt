package com.nx.android.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Formats the library top-bar clock without tying the choice to Android's system setting. */
internal object TopBarTime {
    fun format(
        timestamp: Long,
        hour24: Boolean,
        locale: Locale,
        zone: TimeZone = TimeZone.getDefault(),
    ): String = SimpleDateFormat(if (hour24) "HH:mm" else "h:mm a", locale).apply {
        timeZone = zone
    }.format(Date(timestamp))
}
