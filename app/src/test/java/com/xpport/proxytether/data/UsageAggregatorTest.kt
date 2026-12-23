package com.xpport.proxytether.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class UsageAggregatorTest {

    @Test
    fun aggregateComputesDailyWeeklyAndMonthlyWindowsAccurately() {
        val today = LocalDate.of(2026, 12, 23)
        val buckets = mapOf(
            today to TrafficTotals(100, 200),
            today.minusDays(1) to TrafficTotals(50, 150),
            today.minusDays(6) to TrafficTotals(10, 20), // inside 7-day window
            today.minusDays(7) to TrafficTotals(500, 500), // outside 7-day, inside 30-day
            today.minusDays(29) to TrafficTotals(1000, 2000), // inside 30-day window
            today.minusDays(30) to TrafficTotals(9999, 9999), // outside 30-day window
            today.plusDays(1) to TrafficTotals(777, 777), // future date ignored
        )

        val summary = UsageAggregator.aggregate(buckets, today)

        assertEquals(TrafficTotals(100, 200), summary.daily)
        assertEquals(TrafficTotals(160, 370), summary.weekly)
        assertEquals(TrafficTotals(1660, 2870), summary.monthly)
    }

    @Test
    fun withLiveDeltaAddsUnflushedBytesToAllPeriods() {
        val base = UsageSummary(
            daily = TrafficTotals(10, 20),
            weekly = TrafficTotals(100, 200),
            monthly = TrafficTotals(1000, 2000),
        )
        val live = base.withLiveDelta(deltaUp = 5, deltaDown = 15)

        assertEquals(TrafficTotals(15, 35), live.daily)
        assertEquals(TrafficTotals(105, 215), live.weekly)
        assertEquals(TrafficTotals(1005, 2015), live.monthly)
    }

    @Test
    fun bucketEncodingKeysAndExpirationWork() {
        val date = LocalDate.of(2026, 12, 23)
        val key = UsageAggregator.keyForDate(date)
        assertEquals("day_2026-12-23", key)
        assertEquals(date, UsageAggregator.parseDateFromKey(key))
        assertNull(UsageAggregator.parseDateFromKey("other_key"))
        assertNull(UsageAggregator.parseDateFromKey("day_invalid"))

        val encoded = UsageAggregator.encodeBucket(TrafficTotals(12345L, 67890L))
        assertEquals("12345:67890", encoded)
        assertEquals(TrafficTotals(12345L, 67890L), UsageAggregator.decodeBucket(encoded))
        assertEquals(TrafficTotals(0L, 0L), UsageAggregator.decodeBucket("bad"))

        assertFalse(UsageAggregator.isExpired(date.minusDays(60), date))
        assertTrue(UsageAggregator.isExpired(date.minusDays(61), date))
    }
}
