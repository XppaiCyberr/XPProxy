package com.xpport.proxytether.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.format.DateTimeParseException

private val Context.usageDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "xpproxy_usage_stats"
)

data class TrafficTotals(
    val bytesUp: Long = 0L,
    val bytesDown: Long = 0L,
) {
    val totalBytes: Long get() = bytesUp + bytesDown

    operator fun plus(other: TrafficTotals): TrafficTotals = TrafficTotals(
        bytesUp = bytesUp + other.bytesUp,
        bytesDown = bytesDown + other.bytesDown,
    )
}

data class UsageSummary(
    val daily: TrafficTotals = TrafficTotals(),
    val weekly: TrafficTotals = TrafficTotals(),
    val monthly: TrafficTotals = TrafficTotals(),
) {
    fun withLiveDelta(deltaUp: Long, deltaDown: Long): UsageSummary {
        if (deltaUp <= 0L && deltaDown <= 0L) return this
        val delta = TrafficTotals(deltaUp.coerceAtLeast(0L), deltaDown.coerceAtLeast(0L))
        return UsageSummary(
            daily = daily + delta,
            weekly = weekly + delta,
            monthly = monthly + delta,
        )
    }
}

object UsageAggregator {

    const val RETENTION_DAYS = 60L
    const val WEEKLY_WINDOW_DAYS = 7L
    const val MONTHLY_WINDOW_DAYS = 30L
    private const val KEY_PREFIX = "day_"

    fun keyForDate(date: LocalDate): String = "$KEY_PREFIX$date"

    fun parseDateFromKey(key: String): LocalDate? {
        if (!key.startsWith(KEY_PREFIX)) return null
        return try {
            LocalDate.parse(key.removePrefix(KEY_PREFIX))
        } catch (_: DateTimeParseException) {
            null
        }
    }

    fun encodeBucket(totals: TrafficTotals): String =
        "${totals.bytesUp.coerceAtLeast(0L)}:${totals.bytesDown.coerceAtLeast(0L)}"

    fun decodeBucket(raw: String?): TrafficTotals {
        if (raw.isNullOrBlank()) return TrafficTotals()
        val parts = raw.split(':')
        if (parts.size != 2) return TrafficTotals()
        val up = parts[0].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val down = parts[1].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return TrafficTotals(bytesUp = up, bytesDown = down)
    }

    fun aggregate(
        buckets: Map<LocalDate, TrafficTotals>,
        today: LocalDate = LocalDate.now(),
    ): UsageSummary {
        val weekStart = today.minusDays(WEEKLY_WINDOW_DAYS - 1)
        val monthStart = today.minusDays(MONTHLY_WINDOW_DAYS - 1)

        var dailyUp = 0L
        var dailyDown = 0L
        var weeklyUp = 0L
        var weeklyDown = 0L
        var monthlyUp = 0L
        var monthlyDown = 0L

        for ((date, totals) in buckets) {
            if (date.isAfter(today)) continue
            if (date == today) {
                dailyUp += totals.bytesUp
                dailyDown += totals.bytesDown
            }
            if (!date.isBefore(weekStart)) {
                weeklyUp += totals.bytesUp
                weeklyDown += totals.bytesDown
            }
            if (!date.isBefore(monthStart)) {
                monthlyUp += totals.bytesUp
                monthlyDown += totals.bytesDown
            }
        }

        return UsageSummary(
            daily = TrafficTotals(dailyUp, dailyDown),
            weekly = TrafficTotals(weeklyUp, weeklyDown),
            monthly = TrafficTotals(monthlyUp, monthlyDown),
        )
    }

    fun isExpired(date: LocalDate, today: LocalDate = LocalDate.now()): Boolean {
        val cutoff = today.minusDays(RETENTION_DAYS)
        return date.isBefore(cutoff)
    }
}

class UsageStore(private val context: Context) {

    val usageSummaryFlow: Flow<UsageSummary> = context.usageDataStore.data.map { prefs ->
        val buckets = HashMap<LocalDate, TrafficTotals>()
        for ((prefKey, value) in prefs.asMap()) {
            val date = UsageAggregator.parseDateFromKey(prefKey.name) ?: continue
            val encoded = value as? String ?: continue
            buckets[date] = UsageAggregator.decodeBucket(encoded)
        }
        UsageAggregator.aggregate(buckets, LocalDate.now())
    }

    suspend fun recordTraffic(
        deltaUp: Long,
        deltaDown: Long,
        today: LocalDate = LocalDate.now(),
    ) {
        if (deltaUp <= 0L && deltaDown <= 0L) return
        val todayKey = stringPreferencesKey(UsageAggregator.keyForDate(today))
        context.usageDataStore.edit { prefs ->
            val current = UsageAggregator.decodeBucket(prefs[todayKey])
            val updated = TrafficTotals(
                bytesUp = current.bytesUp + deltaUp.coerceAtLeast(0L),
                bytesDown = current.bytesDown + deltaDown.coerceAtLeast(0L),
            )
            prefs[todayKey] = UsageAggregator.encodeBucket(updated)

            // Prune buckets older than retention window.
            val expiredKeys = prefs.asMap().keys.filter { key ->
                val date = UsageAggregator.parseDateFromKey(key.name)
                date != null && UsageAggregator.isExpired(date, today)
            }
            for (expired in expiredKeys) {
                prefs.remove(expired)
            }
        }
    }

    suspend fun clearUsage() {
        context.usageDataStore.edit { it.clear() }
    }
}
