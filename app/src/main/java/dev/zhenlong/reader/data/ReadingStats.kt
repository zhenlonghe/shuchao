package dev.zhenlong.reader.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/** 统计页的四种视图；TOTAL = 从第一条记录到今天，没有前后可翻。 */
enum class StatsPeriod { WEEK, MONTH, YEAR, TOTAL }

/** [anchor] 所在的那一周（周一起）/ 月 / 年；TOTAL 是 [first]（最早一条记录）到 [anchor]。 */
fun periodRange(period: StatsPeriod, anchor: LocalDate, first: LocalDate = anchor): ClosedRange<LocalDate> = when (period) {
    StatsPeriod.WEEK -> anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).let { it..it.plusDays(6) }
    StatsPeriod.MONTH -> anchor.withDayOfMonth(1).let { it..it.plusMonths(1).minusDays(1) }
    StatsPeriod.YEAR -> anchor.withDayOfYear(1).let { it..it.plusYears(1).minusDays(1) }
    StatsPeriod.TOTAL -> minOf(first, anchor)..anchor
}

/** 前后翻一个周期。 */
fun shiftPeriod(period: StatsPeriod, anchor: LocalDate, delta: Long): LocalDate = when (period) {
    StatsPeriod.WEEK -> anchor.plusWeeks(delta)
    StatsPeriod.MONTH -> anchor.plusMonths(delta)
    StatsPeriod.YEAR -> anchor.plusYears(delta)
    StatsPeriod.TOTAL -> anchor
}

/** 柱状图的一根柱：[start]..[end]（epochDay，含两端）。[label] 写在柱下（null = 不写，天数多时隔几根写一个），[name] 是「读得最久」那句里的叫法。 */
data class ChartBucket(val start: Long, val end: Long, val label: String?, val name: String)

/**
 * 一个周期切成几根柱：周 / 月按天，年按月。TOTAL 看记录有多长——一个多月内按天、一年半内按月、再长按年，
 * 免得刚开始记的时候整张图只有孤零零一根。
 */
fun chartBuckets(period: StatsPeriod, range: ClosedRange<LocalDate>): List<ChartBucket> {
    val start = range.start
    val end = range.endInclusive
    val monthCount = (end.year - start.year) * 12 + end.monthValue - start.monthValue + 1
    fun days(bucket: (LocalDate) -> ChartBucket) = generateSequence(start) { it.plusDays(1) }.takeWhile { it <= end }.map(bucket).toList()
    fun day(date: LocalDate, label: String?, name: String) = ChartBucket(date.toEpochDay(), date.toEpochDay(), label, name)
    fun months(name: (LocalDate) -> String) = (0L until monthCount).map { i ->
        val first = start.withDayOfMonth(1).plusMonths(i)
        ChartBucket(first.toEpochDay(), first.plusMonths(1).toEpochDay() - 1, "${first.monthValue}月", name(first))
    }
    return when {
        period == StatsPeriod.WEEK -> days { day(it, WEEKDAY_NAMES[it.dayOfWeek.value - 1], "周${WEEKDAY_NAMES[it.dayOfWeek.value - 1]}") }
        period == StatsPeriod.MONTH -> days { d ->
            day(d, d.dayOfMonth.takeIf { it == 1 || it % 5 == 0 }?.toString(), "${d.dayOfMonth}日")
        }
        period == StatsPeriod.YEAR -> months { "${it.monthValue}月" }
        end.toEpochDay() - start.toEpochDay() < MAX_DAY_BARS -> days { d ->
            val label = when {
                d.dayOfMonth == 1 -> "${d.monthValue}月"
                d.dayOfMonth % 5 == 0 && d.dayOfMonth < 30 -> "${d.dayOfMonth}"
                else -> null
            }
            day(d, label, "${d.monthValue}月${d.dayOfMonth}日")
        }
        monthCount <= MAX_MONTH_BARS -> months { "${it.year}年${it.monthValue}月" }
        else -> (start.year..end.year).map { y ->
            ChartBucket(LocalDate.of(y, 1, 1).toEpochDay(), LocalDate.of(y, 12, 31).toEpochDay(), "$y", "${y}年")
        }
    }
}

val WEEKDAY_NAMES = listOf("一", "二", "三", "四", "五", "六", "日")
private const val MAX_DAY_BARS = 40
private const val MAX_MONTH_BARS = 18

/** 纵轴一格多少秒：取整齐的数，三格正好盖过 [max]。 */
fun axisStep(max: Int): Int {
    val minutes = intArrayOf(5, 10, 15, 20, 30, 60, 120, 180, 240, 300, 480, 600, 900, 1200, 1800, 2400, 3000, 6000, 9000, 12000, 18000, 30000)
    return (minutes.firstOrNull { it * 60 * AXIS_STEPS >= max } ?: ((max / AXIS_STEPS + 3599) / 3600 * 60)) * 60
}

const val AXIS_STEPS = 3

/** 一条划线或查过的词的时间，统计页数条数用。 */
data class NoteMark(val createdAt: Long, val color: Int)

/**
 * 阅读时长汇总，从 [ReadingDay] 现算（一本书一天一行，表很小）。
 * [bookId] = null 是全部书，否则只算那一本。
 */
class ReadingStats(val days: List<ReadingDay>, notes: List<NoteMark> = emptyList(), zone: ZoneId = ZoneId.systemDefault()) {
    /** 划线（不含查过的词）各在哪一天。 */
    private val highlightDays: List<Long> =
        notes.filter { it.color != LOOKUP_MARK }.map { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate().toEpochDay() }

    /** 最早一条记录是哪天；还没有记录 = null。 */
    val firstDay: LocalDate? = days.minOfOrNull { it.day }?.let(LocalDate::ofEpochDay)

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

    /**
     * 这段时间读完的书：读到 [FINISHED_PROGRESS] 以上，最后一次读落在这段时间里。没有单独记「哪天读完」，
     * 所以读完之后又翻开过的书算在后来那次。[progressOf] 给每本书读到几成。
     */
    fun finishedIn(range: ClosedRange<LocalDate>, progressOf: (String) -> Float?): Int =
        booksIn(range).count { (id, s) ->
            s >= 60 && (progressOf(id) ?: 0f) >= FINISHED_PROGRESS && lastDay(id)?.let { it in range } == true
        }

    val highlightCount: Int get() = highlightDays.size

    fun highlightsIn(range: ClosedRange<LocalDate>): Int = range.epochDays().let { r -> highlightDays.count { it in r } }

    /** 每根柱多少秒。 */
    fun secondsOf(buckets: List<ChartBucket>, bookId: String? = null): List<Int> {
        val perDay = perDay(bookId)
        return buckets.map { b -> (b.start..b.end).sumOf { perDay[it] ?: 0 } }
    }

    /** 平均每天多少秒：只摊到已经过去、并且开始记录之后的日子上。 */
    fun dailyAverage(range: ClosedRange<LocalDate>, today: LocalDate): Int {
        val from = maxOf(range.start, firstDay ?: return 0)
        val to = minOf(range.endInclusive, today)
        val count = to.toEpochDay() - from.toEpochDay() + 1
        return if (count <= 0) 0 else (totalIn(range) / count).toInt()
    }

    /**
     * 比上一个周期多 / 少百分之几。周期还没过完时，只和上一个周期的前同样多天比（[Change.samePart]），否则月初永远是「少了 90%」。
     * 上一个周期没记全（记录从中间开始）或者几乎没读时不比。
     */
    fun change(period: StatsPeriod, anchor: LocalDate, today: LocalDate): Change? {
        if (period == StatsPeriod.TOTAL) return null
        val range = periodRange(period, anchor)
        val before = periodRange(period, shiftPeriod(period, range.start, -1))
        if (before.start < (firstDay ?: return null)) return null
        val ongoing = today < range.endInclusive
        val end = if (ongoing) minOf(before.endInclusive, before.start.plusDays(today.toEpochDay() - range.start.toEpochDay())) else before.endInclusive
        val base = if (end < before.start) 0 else totalIn(before.start..end)
        if (base < 60) return null
        return Change(((totalIn(range) - base) * 100.0 / base).roundToInt(), ongoing)
    }

    data class Change(val percent: Int, val samePart: Boolean)

    fun firstDay(bookId: String): LocalDate? = byBook[bookId]?.minOf { it.day }?.let(LocalDate::ofEpochDay)
    fun lastDay(bookId: String): LocalDate? = byBook[bookId]?.maxOf { it.day }?.let(LocalDate::ofEpochDay)
    fun totalOf(bookId: String): Int = perBook[bookId] ?: 0

    private fun ClosedRange<LocalDate>.epochDays() = start.toEpochDay()..endInclusive.toEpochDay()
}

/** 读到这里就算读完：最后几页常是版权页、广告，很少有人翻到底；文字书的进度本身也是估算。 */
const val FINISHED_PROGRESS = 0.97f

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
