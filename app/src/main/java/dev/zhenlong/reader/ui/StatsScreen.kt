package dev.zhenlong.reader.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zhenlong.reader.ReaderApp
import dev.zhenlong.reader.data.ReadingStats
import dev.zhenlong.reader.data.StatsPeriod
import dev.zhenlong.reader.data.formatDuration
import dev.zhenlong.reader.data.formatShort
import dev.zhenlong.reader.data.heatLevel
import dev.zhenlong.reader.data.periodRange
import dev.zhenlong.reader.data.shiftPeriod
import dev.zhenlong.reader.reader.PagedList
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

private val BookRowHeight = 52.dp
private val CellGap = 2.dp
private val WEEKDAYS = listOf("一", "二", "三", "四", "五", "六", "日")

/**
 * 阅读统计（用户 2026-12-09），从书架搜索框右端的图标进来（用户 2026-12-30，原在设置里）。顶栏右侧「周 月 年」切视图，下面一行「‹ 2026年12月 ›」翻周期：
 * 周 = 七根柱子；月 = 日历，每天按时长深浅着色；年 = GitHub 式热力图 + 十二个月的柱子。
 * 再往下是这段时间读过的书（按时长排，整屏分页），点一本进它自己的统计（[BookStatsScreen]）。
 * 数据是 ReaderApp 里常驻的值，首帧就是完整页面。已经不在书库里的书不列（时长还在，书回来再出现）。
 */
@Composable
fun StatsScreen(onBack: () -> Unit, onOpenBook: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as ReaderApp
    val stats by app.readingStats.collectAsStateWithLifecycle()
    val library by app.library.collectAsStateWithLifecycle()
    // 存进 saveable：从一本书的统计返回时还在同一个视图、同一个周期
    var periodIndex by rememberSaveable { mutableIntStateOf(StatsPeriod.MONTH.ordinal) }
    var anchorDay by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    val period = StatsPeriod.entries[periodIndex]
    val anchor = LocalDate.ofEpochDay(anchorDay)
    val today = LocalDate.now()
    val range = periodRange(period, anchor)

    Column(Modifier.fillMaxSize().background(Color.White).stableSystemBarsPadding()) {
        // 标题不走 TitleBar 的 weight：那样剩余宽度对半分，「周 月 年」贴不到右边
        TitleBar(null, onBack) {
            Text("阅读统计", fontSize = InkType.Title, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxHeight()) {   // 标签自带 12dp 内边距 + 顶栏 12dp = 字贴着 24dp 边距线
                PeriodTab("周", period == StatsPeriod.WEEK) { periodIndex = StatsPeriod.WEEK.ordinal }
                PeriodTab("月", period == StatsPeriod.MONTH) { periodIndex = StatsPeriod.MONTH.ordinal }
                PeriodTab("年", period == StatsPeriod.YEAR) { periodIndex = StatsPeriod.YEAR.ordinal }
            }
        }
        val s = stats ?: return@Column
        val earliest = remember(s) { s.days.minOfOrNull { it.day }?.let(LocalDate::ofEpochDay) }
        PeriodHeader(
            label = periodLabel(period, range, today),
            summary = summaryOf(s.totalIn(range), s.daysReadIn(range)),
            canPrev = earliest != null && range.start > earliest,
            canNext = range.endInclusive < today,
            onShift = { anchorDay = shiftPeriod(period, anchor, it).toEpochDay() },
        )
        val perDay = s.perDay()
        Column(Modifier.padding(horizontal = ScreenMargin)) {
            when (period) {
                StatsPeriod.WEEK -> BarChart(
                    values = (0L..6L).map { perDay[range.start.plusDays(it).toEpochDay()] ?: 0 },
                    labels = WEEKDAYS,
                    current = (today.toEpochDay() - range.start.toEpochDay()).toInt(),
                )
                StatsPeriod.MONTH -> MonthCalendar(range.start, perDay, today)
                StatsPeriod.YEAR -> {
                    YearHeatmap(anchor.year, perDay, today)
                    Spacer(Modifier.height(16.dp))
                    BarChart(
                        values = monthTotals(anchor.year, perDay),
                        labels = (1..12).map { "$it" },
                        current = if (today.year == anchor.year) today.monthValue - 1 else -1,
                        height = 96.dp,
                    )
                }
            }
        }
        val books = remember(library) { library?.all?.associateBy { it.id }.orEmpty() }
        val rows = remember(s, books, range) {
            s.booksIn(range).filter { it.second >= 60 }.mapNotNull { (id, sec) -> books[id]?.let { Triple(id, it.title, sec) } }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f)) {
            PagedList(rows.size, BookRowHeight) { i, height ->
                val (id, title, seconds) = rows[i]
                DurationRow(title, seconds, height) { onOpenBook(id) }
            }
        }
    }
}

/** 一本书的统计：累计 / 读了几天 / 最近一次，按年的热力图和每月柱子。 */
@Composable
fun BookStatsScreen(bookId: String, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as ReaderApp
    val stats by app.readingStats.collectAsStateWithLifecycle()
    val library by app.library.collectAsStateWithLifecycle()
    val book = remember(library) { library?.all?.firstOrNull { it.id == bookId } }
    val today = LocalDate.now()

    Column(Modifier.fillMaxSize().background(Color.White).stableSystemBarsPadding()) {
        TitleBar(book?.title ?: "", onBack)
        val s = stats ?: return@Column
        val first = s.firstDay(bookId)
        val last = s.lastDay(bookId)
        var year by rememberSaveable { mutableIntStateOf((last ?: today).year) }
        Row(Modifier.fillMaxWidth().padding(horizontal = ScreenMargin).padding(top = 8.dp, bottom = 4.dp)) {
            Figure("累计", formatDuration(s.totalOf(bookId)), Modifier.weight(1f))
            Figure("读过", "${s.perDay(bookId).count { it.value >= 60 }} 天", Modifier.weight(1f))
            Figure("最近", last?.let { dateLabel(it, today) } ?: "—", Modifier.weight(1f))
        }
        if (first != null) {
            Text(
                "${dateLabel(first, today, withYear = true)}开始读",
                Modifier.padding(horizontal = ScreenMargin, vertical = 4.dp),
                fontSize = InkType.Caption,
                color = SecondaryInk,
            )
        }
        val perDay = s.perDay(bookId)
        val yearRange = LocalDate.of(year, 1, 1).let { periodRange(StatsPeriod.YEAR, it) }
        PeriodHeader(
            label = "${year}年",
            summary = summaryOf(s.totalIn(yearRange, bookId), s.daysReadIn(yearRange, bookId)),
            canPrev = first != null && first.year < year,
            canNext = year < today.year,
            onShift = { year += it.toInt() },
        )
        Column(Modifier.padding(horizontal = ScreenMargin)) {
            YearHeatmap(year, perDay, today)
            Spacer(Modifier.height(24.dp))
            BarChart(
                values = monthTotals(year, perDay),
                labels = (1..12).map { "$it" },
                current = if (today.year == year) today.monthValue - 1 else -1,
                height = 120.dp,
            )
        }
    }
}

@Composable
private fun PeriodTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxHeight().clickable(onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = InkType.Control, textDecoration = if (selected) TextDecoration.Underline else null)
    }
}

/** 「‹ 2026年12月 ›」+ 下面一行灰字合计；翻不动的方向箭头画成描边灰、点了不动。 */
@Composable
private fun PeriodHeader(label: String, summary: String, canPrev: Boolean, canNext: Boolean, onShift: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp)) {
        Row(Modifier.padding(horizontal = ScreenMargin - BarIconInset), verticalAlignment = Alignment.CenterVertically) {
            Chevron(forward = false, enabled = canPrev) { onShift(-1) }
            Text(label, fontSize = InkType.Title, fontWeight = FontWeight.Medium)
            Chevron(forward = true, enabled = canNext) { onShift(1) }
        }
        Text(summary, Modifier.padding(horizontal = ScreenMargin), fontSize = InkType.Caption, color = SecondaryInk)
    }
}

@Composable
private fun Chevron(forward: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val color = if (enabled) Color.Black else EdgeGray
    Canvas(
        Modifier.size(48.dp).then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics { contentDescription = if (forward) "下一段" else "上一段" },
    ) {
        val h = 7.dp.toPx()                         // 半高；宽 = 半高，和 ic_back 的箭头差不多大
        val tip = if (forward) h / 2 else -h / 2
        val cx = size.width / 2
        val cy = size.height / 2
        val path = Path().apply {
            moveTo(cx - tip, cy - h)
            lineTo(cx + tip, cy)
            lineTo(cx - tip, cy + h)
        }
        drawPath(path, color, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun Figure(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, fontSize = InkType.Caption, color = SecondaryInk)
        Text(value, Modifier.padding(top = 2.dp), fontSize = InkType.Body, maxLines = 1)
    }
}

@Composable
private fun DurationRow(title: String, seconds: Int, height: Dp, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(height).clickable(onClick = onClick).padding(horizontal = ScreenMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = InkType.Body, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        Text(formatDuration(seconds), Modifier.padding(start = 16.dp), fontSize = InkType.Caption, color = SecondaryInk, maxLines = 1)
    }
}

/**
 * 柱状图：黑柱、顶上写时长、底下一道描边灰基线和标签。[current] = 今天 / 这个月那一根，标签加粗。
 * 柱高按这组里的最大值等比，所以只看相对多少；具体数写在柱顶。
 */
@Composable
private fun BarChart(values: List<Int>, labels: List<String>, current: Int, height: Dp = 140.dp) {
    val max = values.maxOrNull()?.takeIf { it > 0 } ?: 1
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.Bottom) {
            values.forEachIndexed { i, v ->
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                    Text(formatShort(v), fontSize = InkType.PageChrome, color = SecondaryInk, maxLines = 1)
                    val barHeight = (height - 20.dp) * (v.toFloat() / max)
                    if (barHeight > 0.dp) Box(Modifier.padding(top = 2.dp).fillMaxWidth(0.5f).height(barHeight).background(Color.Black))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(OnePx).background(EdgeGray))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            labels.forEachIndexed { i, label ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        label, fontSize = InkType.Small, maxLines = 1,
                        color = if (i == current) Color.Black else SecondaryInk,
                        fontWeight = if (i == current) FontWeight.Bold else null,
                    )
                }
            }
        }
    }
}

/** 月历：一行一周（周一起），每天一格按时长深浅着色、左上角写日期；今天的日期加粗，还没到的日子只写灰字。 */
@Composable
private fun MonthCalendar(first: LocalDate, perDay: Map<Long, Int>, today: LocalDate) {
    val start = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val last = first.with(TemporalAdjusters.lastDayOfMonth())
    val weeks = (ChronoUnit.DAYS.between(start, last) / 7 + 1).toInt()
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            WEEKDAYS.forEach { Text(it, Modifier.weight(1f), fontSize = InkType.Small, color = SecondaryInk) }
        }
        for (w in 0 until weeks) {
            Row(Modifier.fillMaxWidth().padding(bottom = CellGap), horizontalArrangement = Arrangement.spacedBy(CellGap)) {
                for (d in 0 until 7) {
                    val date = start.plusDays((w * 7 + d).toLong())
                    val cell = Modifier.weight(1f).height(44.dp)
                    if (date.month != first.month) {
                        Spacer(cell)
                        continue
                    }
                    val seconds = perDay[date.toEpochDay()] ?: 0
                    val level = heatLevel(seconds)
                    val future = date > today
                    Box(
                        cell.then(
                            if (level == 0) Modifier.border(OnePx, if (future) Color.Transparent else EdgeGray)
                            else Modifier.background(HeatLevels[level]),
                        ).semantics { contentDescription = "${date.dayOfMonth}日 " + if (level == 0) "没读" else formatDuration(seconds) },
                    ) {
                        Text(
                            "${date.dayOfMonth}",
                            Modifier.padding(start = 5.dp, top = 3.dp),
                            fontSize = InkType.PageChrome,
                            color = when {
                                future -> EdgeGray
                                level >= 3 -> Color.White
                                else -> Color.Black
                            },
                            fontWeight = if (date == today) FontWeight.Bold else null,
                        )
                    }
                }
            }
        }
        HeatLegend()
    }
}

/**
 * GitHub 式全年热力图：一列一周（周一起），一行一个星期几；左边标「一 三 五」，上面在每月第一周标月份。
 * 一年 53–54 列，格子边长按宽度算（本机约 8dp）。没读的日子白底细边，今天之后的不画。
 */
@Composable
private fun YearHeatmap(year: Int, perDay: Map<Long, Int>, today: LocalDate) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = InkType.PageChrome, color = SecondaryInk)
    val jan1 = LocalDate.of(year, 1, 1)
    val firstMonday = jan1.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val dec31 = LocalDate.of(year, 12, 31)
    val weeks = (ChronoUnit.DAYS.between(firstMonday, dec31) / 7 + 1).toInt()
    Column {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val labelWidth = 18.dp
            val monthRow = 16.dp
            val cell = (maxWidth - labelWidth - CellGap * (weeks - 1)) / weeks
            val height = monthRow + cell * 7 + CellGap * 6
            val onePx = OnePx
            Canvas(Modifier.fillMaxWidth().height(height).semantics { contentDescription = "${year}年每天的阅读时长" }) {
                val c = cell.toPx()
                val g = CellGap.toPx()
                val left = labelWidth.toPx()
                val top = monthRow.toPx()
                val edge = onePx.toPx()
                for ((row, label) in listOf(0 to "一", 2 to "三", 4 to "五")) {
                    val text = measurer.measure(label, labelStyle)
                    drawText(text, topLeft = Offset(0f, top + row * (c + g) + (c - text.size.height) / 2))
                }
                for (m in 1..12) {
                    val col = ChronoUnit.DAYS.between(firstMonday, LocalDate.of(year, m, 1)) / 7
                    drawText(measurer.measure("${m}月", labelStyle), topLeft = Offset(left + col * (c + g), 0f))
                }
                var date = jan1
                while (date <= dec31 && date <= today) {
                    val days = ChronoUnit.DAYS.between(firstMonday, date)
                    val x = left + (days / 7) * (c + g)
                    val y = top + (date.dayOfWeek.value - 1) * (c + g)
                    val level = heatLevel(perDay[date.toEpochDay()] ?: 0)
                    if (level == 0) {
                        drawRect(EdgeGray, Offset(x + edge / 2, y + edge / 2), Size(c - edge, c - edge), style = Stroke(edge))
                    } else {
                        drawRect(HeatLevels[level], Offset(x, y), Size(c, c))
                    }
                    date = date.plusDays(1)
                }
            }
        }
        HeatLegend()
    }
}

/** 「少 □■■■■ 多」，右对齐；档位见 [heatLevel]。 */
@Composable
private fun HeatLegend() {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        Text("少", fontSize = InkType.PageChrome, color = SecondaryInk)
        HeatLevels.forEachIndexed { level, color ->
            Box(
                Modifier.padding(start = if (level == 0) 6.dp else CellGap).size(10.dp)
                    .then(if (level == 0) Modifier.border(OnePx, EdgeGray) else Modifier.background(color)),
            )
        }
        Text("多", Modifier.padding(start = 6.dp), fontSize = InkType.PageChrome, color = SecondaryInk)
    }
}

private fun monthTotals(year: Int, perDay: Map<Long, Int>): List<Int> {
    val totals = IntArray(12)
    for ((day, s) in perDay) {
        val date = LocalDate.ofEpochDay(day)
        if (date.year == year) totals[date.monthValue - 1] += s
    }
    return totals.toList()
}

private fun summaryOf(total: Int, days: Int): String =
    if (total < 60) "这段时间没有读书" else "共 ${formatDuration(total)} · 读了 $days 天"

private fun periodLabel(period: StatsPeriod, range: ClosedRange<LocalDate>, today: LocalDate): String {
    val a = range.start
    val b = range.endInclusive
    return when (period) {
        StatsPeriod.YEAR -> "${a.year}年"
        StatsPeriod.MONTH -> "${a.year}年${a.monthValue}月"
        StatsPeriod.WEEK -> {
            val year = if (a.year != today.year || b.year != today.year) "${a.year}年" else ""
            val end = if (b.month == a.month) "${b.dayOfMonth}日" else "${b.monthValue}月${b.dayOfMonth}日"
            "$year${a.monthValue}月${a.dayOfMonth}日 – $end"
        }
    }
}

private fun dateLabel(date: LocalDate, today: LocalDate, withYear: Boolean = false): String = when {
    date == today -> "今天"
    date == today.minusDays(1) -> "昨天"
    withYear || date.year != today.year -> "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
    else -> "${date.monthValue}月${date.dayOfMonth}日"
}
