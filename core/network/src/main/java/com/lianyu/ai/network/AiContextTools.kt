package com.lianyu.ai.network

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * AiContextTools — 时间格式化。
 * 从 AiService 解耦的纯函数集合, 无状态依赖。
 */
object AiContextTools {

    internal fun formatTimeAgo(nowMs: Long, timestampMs: Long): String {
        val diffSeconds = (nowMs - timestampMs) / 1000L
        return when {
            diffSeconds < 5 -> "刚刚"
            diffSeconds < 60 -> "${diffSeconds}秒"
            diffSeconds < 3600 -> "${diffSeconds / 60}分"
            else -> {
                val hours = diffSeconds / 3600
                val mins = (diffSeconds % 3600) / 60
                if (hours >= 24) {
                    val days = hours / 24
                    "${days}天${hours % 24}小时"
                } else "${hours}小时${mins}分"
            }
        }
    }

    internal fun formatCurrentTime(): String {
        val cal = java.util.Calendar.getInstance()
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val min = cal.get(java.util.Calendar.MINUTE)
        val sec = cal.get(java.util.Calendar.SECOND)
        val weekdayNames = mapOf(
            java.util.Calendar.MONDAY to "周一", java.util.Calendar.TUESDAY to "周二",
            java.util.Calendar.WEDNESDAY to "周三", java.util.Calendar.THURSDAY to "周四",
            java.util.Calendar.FRIDAY to "周五", java.util.Calendar.SATURDAY to "周六",
            java.util.Calendar.SUNDAY to "周日"
        )
        val weekdayName = weekdayNames[cal.get(java.util.Calendar.DAY_OF_WEEK)] ?: ""
        return "$weekdayName ${String.format("%02d", hour)}:${String.format("%02d", min)}:${String.format("%02d", sec)}"
    }

    internal fun formatGapDuration(ms: Long): String {
        val totalSeconds = ms / 1000L
        val days = totalSeconds / 86400
        val hours = (totalSeconds % 86400) / 3600
        val mins = (totalSeconds % 3600) / 60
        val secs = totalSeconds % 60
        return when {
            days > 0 -> "${days}天${hours}时${mins}分${secs}秒"
            hours > 0 -> "${hours}时${mins}分${secs}秒"
            mins > 0 -> "${mins}分${secs}秒"
            else -> "${secs}秒"
        }
    }

    fun buildCurrentTimeContext(): String {
        val zone = TimeZone.getDefault()
        val formatter = SimpleDateFormat("yyyy年MM月dd日 EEEE HH:mm:ss", Locale.CHINA).apply {
            timeZone = zone
        }
        val now = formatter.format(Date(System.currentTimeMillis()))
        return "当前精确时间：$now（${zone.id}）。如果用户问今天、现在、几点几分几秒、星期几、多久、刚才、明天等时间相关问题，必须以这个精确时间为准，不要猜测或编造。"
    }

}
