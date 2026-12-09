package com.example.data.local

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 阅读时长统计：按自然日累计分钟数，保留最近 60 天。
 * 只记录「在阅读器里停留的时间」，不做任何内容或行为采集。
 */
class ReadingStatsStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences by lazy { appContext.getSharedPreferences("reading_stats", Context.MODE_PRIVATE) }

    data class Summary(
        val todayMinutes: Int = 0,
        val weekMinutes: Int = 0,
        val totalMinutes: Int = 0,
        val streakDays: Int = 0,
        /** 最近 7 天，从早到晚。 */
        val daily: List<DailyMinutes> = emptyList()
    ) {
        val totalHoursText: String get() = formatDuration(totalMinutes)
        val weekText: String get() = formatDuration(weekMinutes)
        val todayText: String get() = formatDuration(todayMinutes)
    }

    data class DailyMinutes(val day: LocalDate, val minutes: Int)

    suspend fun record(minutes: Double) = withContext(Dispatchers.IO) {
        if (!minutes.isFinite() || minutes <= 0.0 || minutes > 24 * 60) return@withContext
        mutationMutex.withLock {
            val today = LocalDate.now()
            val key = today.format(STORAGE_DATE)
            val current = preferences.getFloat(key, 0f)
            val updated = current + minutes.toFloat()
            val total = preferences.getFloat("lifetime_minutes", preferences.all.values.filterIsInstance<Float>().sum())
            val editor = preferences.edit()
                .putFloat(key, updated)
                .putFloat("lifetime_minutes", total + minutes.toFloat())
            val cutoff = today.minusDays(60)
            for (storedKey in preferences.all.keys) {
                val date = runCatching { LocalDate.parse(storedKey, STORAGE_DATE) }.getOrNull() ?: continue
                if (date.isBefore(cutoff)) editor.remove(storedKey)
            }
            check(editor.commit()) { "无法保存阅读统计" }
        }
    }

    suspend fun read(): Summary = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val today = LocalDate.now()
            val weekStart = today.minusDays(6)
            var total = 0.0
            val allDays = HashMap<LocalDate, Int>()
            val stored = preferences.all
            val lifetimeRaw = (stored["lifetime_minutes"] as? Float)
            for ((key, value) in stored) {
                if (key == "lifetime_minutes" || value !is Float) continue
                val date = runCatching { LocalDate.parse(key, STORAGE_DATE) }.getOrNull() ?: continue
                if (date.isAfter(today)) continue
                total += value
                val dayMinutes = value.toInt().coerceAtLeast(0)
                if (dayMinutes > 0) allDays[date] = dayMinutes
            }
            val daily = (0..6).map { offset ->
                val day = weekStart.plusDays(offset.toLong())
                DailyMinutes(day, allDays[day] ?: 0)
            }
            var streak = 0
            var cursor = if ((allDays[today] ?: 0) > 0) today else today.minusDays(1)
            while ((allDays[cursor] ?: 0) > 0 && streak < 60) {
                streak++
                cursor = cursor.minusDays(1)
            }
            Summary(
                todayMinutes = allDays[today] ?: 0,
                weekMinutes = daily.sumOf { it.minutes },
                totalMinutes = (lifetimeRaw ?: total.toFloat()).toInt().coerceAtLeast(0),
                streakDays = streak,
                daily = daily
            )
        }
    }

    private companion object {
        val mutationMutex = Mutex()
        val STORAGE_DATE: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

        fun formatDuration(minutes: Int): String = when {
            minutes < 60 -> "$minutes 分钟"
            else -> "${minutes / 60} 小时 ${minutes % 60} 分"
        }
    }
}
