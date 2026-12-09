package dev.zhenlong.reader.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** 统计页的三种视图。 */
enum class StatsPeriod { WEEK, MONTH, YEAR }

/** [anchor] 所在的那一周（周一起）/ 月 / 年。 */
fun periodRange(period: StatsPeriod, anchor: LocalDate): ClosedRange<LocalDate> = when (period) {
    StatsPeriod.WEEK -> anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).let { it..it.plusDays(6) }
    StatsPeriod.MONTH -> anchor.withDayOfMonth(1).let { it..it.plusMonths(1).minusDays(1) }
    StatsPeriod.YEAR -> anchor.withDayOfYear(1).let { it..it.plusYears(1).minusDays(1) }
}

/** 前后翻一个周期。 */
fun shiftPeriod(period: StatsPeriod, anchor: LocalDate, delta: Long): LocalDate = when (period) {
    StatsPeriod.WEEK -> anchor.plusWeeks(delta)
    StatsPeriod.MONTH -> anchor.plusMonths(delta)
    StatsPeriod.YEAR -> anchor.plusYears(delta)
}

/**
 * 阅读时长汇总，从 [ReadingDay] 现算（一本书一天一行，表很小）。
 * [bookId] = null 是全部书，否则只算那一本。
 */
class ReadingStats(val days: List<ReadingDay>) {
    val total: Int = days.sumOf { it.seconds }

    /** 每本书的累计（秒）。 */
    val perBook: Map<String, Int> = days.groupingBy { it.bookId }.fold(0) { acc, d -> acc + d.seconds }

    private val all: Map<Long, Int> = days.groupingBy { it.day }.fold(0) { acc, d -> acc + d.seconds }
    private val byBook: Map<String, List<ReadingDay>> = days.groupBy { it.bookId }

    /** 每天读了多少秒（epochDay → 秒）。 */
    fun perDay(bookId: String? = null): Map<Long, Int> =
        if (bookId == null) all else byBook[bookId].orEmpty().associate { it.day to it.seconds }

    fun totalIn(range: ClosedRange<LocalDate>, bookId: String? = null): Int =
        perDay(bookId).entries.sumOf { (day, s) -> if (day in range.epochDays()) s else 0 }

    /** 这段时间里读满一分钟的天数。 */
    fun daysReadIn(range: ClosedRange<LocalDate>, bookId: String? = null): Int =
        perDay(bookId).count { (day, s) -> day in range.epochDays() && s >= 60 }

    /** 这段时间里读过的书，按时长从多到少。 */
    fun booksIn(range: ClosedRange<LocalDate>): List<Pair<String, Int>> {
        val r = range.epochDays()
        return days.filter { it.day in r }.groupingBy { it.bookId }.fold(0) { acc, d -> acc + d.seconds }
            .entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    fun firstDay(bookId: String): LocalDate? = byBook[bookId]?.minOf { it.day }?.let(LocalDate::ofEpochDay)
    fun lastDay(bookId: String): LocalDate? = byBook[bookId]?.maxOf { it.day }?.let(LocalDate::ofEpochDay)
    fun totalOf(bookId: String): Int = perBook[bookId] ?: 0

    private fun ClosedRange<LocalDate>.epochDays() = start.toEpochDay()..endInclusive.toEpochDay()
}

/** 热力图的深浅档：0 = 没读（或不满 1 分钟），1–4 = 15 分钟 / 半小时 / 1 小时为界。固定阈值，一眼能读出「这天读了多久」。 */
fun heatLevel(seconds: Int): Int = when {
    seconds < 60 -> 0
    seconds < 15 * 60 -> 1
    seconds < 30 * 60 -> 2
    seconds < 60 * 60 -> 3
    else -> 4
}

/** 「不到 1 分钟」「45 分钟」「3 小时」「3 小时 20 分」。 */
fun formatDuration(seconds: Int): String {
    val minutes = seconds / 60
    return when {
        minutes < 1 -> "不到 1 分钟"
        minutes < 60 -> "$minutes 分钟"
        minutes % 60 == 0 -> "${minutes / 60} 小时"
        else -> "${minutes / 60} 小时 ${minutes % 60} 分"
    }
}

/** 柱子顶上的短标注：「45分」「3.5时」；不满 1 分钟不写。 */
fun formatShort(seconds: Int): String {
    val minutes = seconds / 60
    return when {
        minutes < 1 -> ""
        minutes < 60 -> "${minutes}分"
        else -> "%.1f时".format(minutes / 60f).replace(".0时", "时")
    }
}
