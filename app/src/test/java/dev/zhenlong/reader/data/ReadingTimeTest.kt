package dev.zhenlong.reader.data

import dev.zhenlong.reader.reader.ReadingClock
import java.time.LocalDate
import org.junit.Assert.assertEquals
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
