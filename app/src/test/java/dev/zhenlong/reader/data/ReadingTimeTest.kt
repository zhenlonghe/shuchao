package dev.zhenlong.reader.data

import dev.zhenlong.reader.reader.ReadingClock
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTimeTest {
    private var t = 0L
    private val written = mutableListOf<Pair<String, Int>>()
    private val clock = ReadingClock(now = { t }, persist = { id, s -> written += id to s }, capMs = 300_000)

    @Test fun sumsGapsAndCapsIdle() {
        clock.start("a")
        t += 30_000; clock.poke()
        t += 3_600_000; clock.poke()           // 放下一小时：只算 5 分钟
        t += 10_000
        clock.stop()                            // 最后一段 10s
        assertEquals(listOf("a" to 30 + 300 + 10), written)
    }

    @Test fun pokeWhileStoppedIsIgnored() {
        clock.poke()
        clock.start("a")
        clock.stop()
        t += 60_000
        clock.poke()
        assertEquals(emptyList<Pair<String, Int>>(), written)
    }

    @Test fun switchingBookStopsPrevious() {
        clock.start("a"); t += 20_000
        clock.start("a")                        // 同一本：不重启
        t += 5_000
        clock.start("b")
        assertEquals(listOf("a" to 25), written)
    }

    @Test fun keepsSubSecondRemainder() {
        clock.start("a"); t += 1_500; clock.stop()
        clock.start("a"); t += 1_500; clock.stop()
        assertEquals(listOf("a" to 1, "a" to 2), written)
    }

    @Test fun periodsAndRanges() {
        val wed = LocalDate.of(2026, 12, 9)
        assertEquals(LocalDate.of(2026, 12, 7)..LocalDate.of(2026, 12, 13), periodRange(StatsPeriod.WEEK, wed))
        assertEquals(LocalDate.of(2026, 12, 1)..LocalDate.of(2026, 12, 31), periodRange(StatsPeriod.MONTH, wed))
        assertEquals(LocalDate.of(2026, 1, 1)..LocalDate.of(2026, 12, 31), periodRange(StatsPeriod.YEAR, wed))
        assertEquals(LocalDate.of(2026, 11, 9), shiftPeriod(StatsPeriod.MONTH, wed, -1))
    }

    @Test fun statsByPeriodAndBook() {
        val today = LocalDate.of(2026, 12, 9)   // 周三
        val d = today.toEpochDay()
        val stats = ReadingStats(
            listOf(
                ReadingDay("a", d, 60), ReadingDay("b", d, 300),
                ReadingDay("a", d - 2, 100),       // 周一
                ReadingDay("a", d - 3, 1000),      // 上周日
            ),
        )
        val week = periodRange(StatsPeriod.WEEK, today)
        assertEquals(460, stats.totalIn(week))
        assertEquals(2, stats.daysReadIn(week))
        assertEquals(listOf("b" to 300, "a" to 160), stats.booksIn(week))
        assertEquals(1460, stats.total)
        assertEquals(1160, stats.totalOf("a"))
        assertEquals(LocalDate.of(2026, 12, 6), stats.firstDay("a"))
        assertEquals(mapOf(d to 300L.toInt()), stats.perDay("b"))
        assertEquals(listOf(0, 1, 2, 3, 4), listOf(59, 60, 900, 1800, 3600).map(::heatLevel))
    }

    @Test fun totalPeriodStartsAtFirstRecord() {
        val today = LocalDate.of(2026, 12, 30)
        val first = LocalDate.of(2026, 12, 9)
        assertEquals(first..today, periodRange(StatsPeriod.TOTAL, today, first))
        assertEquals(today..today, periodRange(StatsPeriod.TOTAL, today))
    }

    @Test fun bucketsCoverTheRange() {
        val day = LocalDate.of(2026, 12, 30)
        fun of(p: StatsPeriod, first: LocalDate = day) = chartBuckets(p, periodRange(p, day, first))
        assertEquals(listOf("一", "二", "三", "四", "五", "六", "日"), of(StatsPeriod.WEEK).map { it.label })
        assertEquals(31, of(StatsPeriod.MONTH).size)
        assertEquals(listOf("1", "5", "10", "15", "20", "25", "30"), of(StatsPeriod.MONTH).mapNotNull { it.label })
        assertEquals("10日", of(StatsPeriod.MONTH)[9].name)
        val year = of(StatsPeriod.YEAR)
        assertEquals(12, year.size)
        assertEquals(LocalDate.of(2026, 1, 1).toEpochDay(), year.first().start)
        assertEquals(LocalDate.of(2026, 12, 31).toEpochDay(), year.last().end)
        // 总：22 天按天，跨年 5 个月按月，三年按年
        assertEquals(22, of(StatsPeriod.TOTAL, LocalDate.of(2026, 12, 9)).size)
        assertEquals(5, of(StatsPeriod.TOTAL, LocalDate.of(2026, 8, 20)).size)
        assertEquals(listOf("2024", "2025", "2026"), of(StatsPeriod.TOTAL, LocalDate.of(2024, 3, 1)).map { it.label })
        for (p in StatsPeriod.entries) of(p, LocalDate.of(2026, 6, 6)).zipWithNext { a, b -> assertEquals(a.end + 1, b.start) }
    }

    @Test fun axisIsRoundAndCoversMax() {
        assertEquals(15 * 60, axisStep(41 * 60))
        assertEquals(3600, axisStep(150 * 60))
        assertEquals(5 * 60, axisStep(0))
        for (max in listOf(1, 900, 901, 7_300, 80_000, 9_000_000)) assertTrue(axisStep(max) * AXIS_STEPS >= max)
    }

    @Test fun averageFinishedAndHighlights() {
        val today = LocalDate.of(2026, 12, 9)
        val d = today.toEpochDay()
        val at = today.atTime(23, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        val stats = ReadingStats(
            listOf(ReadingDay("a", d, 600), ReadingDay("a", d - 1, 600), ReadingDay("b", d - 1, 600), ReadingDay("c", d, 30)),
            listOf(NoteMark(at, 0), NoteMark(at, LOOKUP_MARK), NoteMark(at - 86_400_000, 1)), ZoneOffset.UTC,
        )
        val month = periodRange(StatsPeriod.MONTH, today)
        assertEquals((1800 + 30) / 2, stats.dailyAverage(month, today))      // 只摊到开始记录之后的两天
        val progress = mapOf("a" to 0.98f, "b" to 0.5f, "c" to 1f)
        assertEquals(1, stats.finishedIn(month, progress::get))              // b 没读完，c 不满一分钟
        assertEquals(0, stats.finishedIn(today.minusDays(1)..today.minusDays(1), progress::get))
        assertEquals(2, stats.highlightsIn(month))                            // 查过的词不算
        assertEquals(1, stats.highlightsIn(today..today))
        assertEquals(2, stats.highlightCount)
    }

    @Test fun changeComparesSamePartOfLastPeriod() {
        val mon = LocalDate.of(2026, 12, 14).toEpochDay()
        val stats = ReadingStats((-7L..2L).map { ReadingDay("a", mon + it, if (it < 0) 600 else 900) })
        val wed = LocalDate.of(2026, 12, 16)
        assertEquals(ReadingStats.Change(50, samePart = true), stats.change(StatsPeriod.WEEK, wed, wed))
        assertEquals(ReadingStats.Change(-36, samePart = false), stats.change(StatsPeriod.WEEK, wed, wed.plusDays(10)))
        assertNull(stats.change(StatsPeriod.WEEK, wed.minusWeeks(1), wed))   // 再往前没有记录
        assertNull(stats.change(StatsPeriod.MONTH, wed, wed))
        assertNull(stats.change(StatsPeriod.TOTAL, wed, wed))
    }

    @Test fun formats() {
        assertEquals("不到 1 分钟", formatDuration(59))
        assertEquals("45 分钟", formatDuration(45 * 60 + 30))
        assertEquals("2 小时", formatDuration(7200))
        assertEquals("3 小时 20 分", formatDuration(12_000))
        assertEquals("45分", formatShort(2700))
        assertEquals("2时", formatShort(7200))
        assertEquals("3.5时", formatShort(12_600))
    }
}
