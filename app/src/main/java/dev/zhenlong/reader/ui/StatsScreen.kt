package dev.zhenlong.reader.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import dev.zhenlong.reader.R
import dev.zhenlong.reader.ReaderApp
import dev.zhenlong.reader.data.Book
import dev.zhenlong.reader.data.ReadingStats
import dev.zhenlong.reader.data.StatsPeriod
import dev.zhenlong.reader.data.chartBuckets
import dev.zhenlong.reader.data.formatDuration
import dev.zhenlong.reader.data.periodRange
import dev.zhenlong.reader.data.shiftPeriod
import dev.zhenlong.reader.reader.PagedList
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val BookRowHeight = 60.dp
private val StatsCoverWidth = 36.dp
private val StatsCoverHeight = 50.dp
private val FirstPeriod = StatsPeriod.MONTH
/** 一屏书单最多这么多本，换视图前先读这几张封面。 */
private const val FIRST_ROWS = 8

/**
 * 阅读统计（用户 2026-12-09），从书架搜索框右端的图标进来。2026-12-30 参考微信读书改版：
 * 顶栏右侧「周 月 年 总」切视图，「‹ 2026年12月 ›」或左右滑翻周期；往下是总时长（大字）+ 日均、和上一周期比，
 * 四个数（读了几天 / 读过 / 读完 / 划线），蓝色柱状图（月、年可以换成日历 / 热力图），最后是读过的书，横条长短 = 时长。
 * 点一本进它自己的统计（[BookStatsScreen]）。
 *
 * 数据是 ReaderApp 里常驻的值，封面在切过去之前读进内存：每换一次只刷一次屏。已经不在书库里的书不列（时长和本数仍算）。
 */
@Composable
fun StatsScreen(onBack: () -> Unit, onOpenBook: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as ReaderApp
    val stats by app.readingStats.collectAsStateWithLifecycle()
    val library by app.library.collectAsStateWithLifecycle()
    val reads by app.reads.collectAsStateWithLifecycle()
    // 存进 saveable：从一本书的统计返回时还在同一个视图、同一个周期
    var periodIndex by rememberSaveable { mutableIntStateOf(FirstPeriod.ordinal) }
    var anchorDay by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    var grid by rememberSaveable { mutableStateOf(false) }
    val period = StatsPeriod.entries[periodIndex]
    val anchor = LocalDate.ofEpochDay(anchorDay)
    val today = LocalDate.now()
    val s = stats
    val first = s?.firstDay ?: today
    val range = remember(period, anchor, first) { periodRange(period, anchor, first) }

    val scope = rememberCoroutineScope()
    var switching by remember { mutableStateOf<Job?>(null) }
    fun show(next: StatsPeriod, at: LocalDate) {
        switching?.cancel()
        switching = scope.launch {
            if (s != null) app.preloadStatsCovers(s.booksIn(periodRange(next, at, first)).take(FIRST_ROWS).map { it.first })
            periodIndex = next.ordinal
            anchorDay = at.toEpochDay()
        }
    }
    val canPrev = period != StatsPeriod.TOTAL && range.start > first
    val canNext = period != StatsPeriod.TOTAL && range.endInclusive < today
    fun shift(delta: Int) {
        if (if (delta < 0) canPrev else canNext) show(period, shiftPeriod(period, anchor, delta.toLong()))
    }

    Column(
        Modifier.fillMaxSize().background(Color.White).stableSystemBarsPadding()
            .horizontalPageSwipe(period, anchor, s) { shift(it) },
    ) {
        // 标题不走 TitleBar 的 weight：那样剩余宽度对半分，页签贴不到右边
        TitleBar(null, onBack) {
            Text("阅读统计", fontSize = InkType.Title, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxHeight()) {   // 标签自带 12dp 内边距 + 顶栏 12dp = 字贴着 24dp 边距线
                // 换视图时回到今天所在的那一段：看着去年切到「周」，没人想看去年的某一周
                for ((p, label) in listOf(StatsPeriod.WEEK to "周", StatsPeriod.MONTH to "月", StatsPeriod.YEAR to "年", StatsPeriod.TOTAL to "总")) {
                    PeriodTab(label, period == p) { if (period != p) show(p, today) }
                }
            }
        }
        if (s == null) return@Column
        if (period == StatsPeriod.TOTAL) {
            Box(Modifier.height(PeriodBarHeight).padding(horizontal = ScreenMargin), contentAlignment = Alignment.CenterStart) {
                Text("${dateLabel(first, today, withYear = true)}至今", fontSize = InkType.Title, fontWeight = FontWeight.Medium)
            }
        } else {
            PeriodBar(periodLabel(period, range, today), canPrev, canNext) { shift(it) }
        }
        val total = s.totalIn(range)
        Column(Modifier.padding(horizontal = ScreenMargin)) {
            Hero(total, if (total < 60) "这段时间没有读书" else buildString {
                append("日均 ${formatDuration(s.dailyAverage(range, today))}")
                s.change(period, anchor, today)?.let { c ->
                    val before = when (period) { StatsPeriod.WEEK -> "上周"; StatsPeriod.MONTH -> "上月"; else -> "去年" }
                    append(" · 比$before${if (c.samePart) "同期" else ""}")
                    append(if (c.percent == 0) "持平" else "${if (c.percent > 0) "多" else "少"} ${abs(c.percent)}%")
                }
            })
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 14.dp)) {
                val readBooks = s.booksIn(range).count { it.second >= 60 }
                val finished = s.finishedIn(range) { reads?.get(it)?.progress }
                Figure("阅读", "${s.daysReadIn(range)}", "天", Modifier.weight(1f))
                Figure("读过", "$readBooks", "本", Modifier.weight(1f))
                Figure("读完", "$finished", "本", Modifier.weight(1f))
                // 「总」的起点是开始记时长的那天，划线比它早：要数全部，不然比「年」还少
                Figure("划线", "${if (period == StatsPeriod.TOTAL) s.highlightCount else s.highlightsIn(range)}", "条", Modifier.weight(1f))
            }
            TimeChart(s, null, period, range, today, grid.takeIf { period == StatsPeriod.MONTH || period == StatsPeriod.YEAR }) { grid = it }
        }
        val rows = remember(s, library, range) {
            val books = library?.byId.orEmpty()
            s.booksIn(range).filter { it.second >= 60 }.mapNotNull { (id, sec) -> books[id]?.let { it to sec } }
        }
        LaunchedEffect(rows) { app.preloadStatsCovers(rows.map { it.first.id }) }   // 后面几屏的封面
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f)) {
            PagedList(rows.size, BookRowHeight) { i, height ->
                val (book, seconds) = rows[i]
                BookRow(book, seconds, seconds.toFloat() / rows[0].second, height) { onOpenBook(book.id) }
            }
        }
    }
}

/** 从书架切过来之前：默认视图头一屏的封面先读进内存。 */
suspend fun preloadFirstStats(app: ReaderApp) {
    val range = periodRange(FirstPeriod, LocalDate.now())
    app.preloadStatsCovers(app.readingStats.value?.booksIn(range).orEmpty().take(FIRST_ROWS).map { it.first })
}

/** 一本书的统计：封面、累计、读了几天 / 最近一次 / 读到几成，按年的热力图（可换成月柱）。 */
@Composable
fun BookStatsScreen(bookId: String, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as ReaderApp
    val stats by app.readingStats.collectAsStateWithLifecycle()
    val library by app.library.collectAsStateWithLifecycle()
    val reads by app.reads.collectAsStateWithLifecycle()
    val book = library?.byId?.get(bookId)
    val today = LocalDate.now()
    var grid by rememberSaveable { mutableStateOf(true) }

    Column(Modifier.fillMaxSize().background(Color.White).stableSystemBarsPadding()) {
        TitleBar(book?.title ?: "", onBack)
        val s = stats ?: return@Column
        val first = s.firstDay(bookId)
        val last = s.lastDay(bookId)
        var year by rememberSaveable { mutableIntStateOf((last ?: today).year) }
        Row(Modifier.fillMaxWidth().padding(horizontal = ScreenMargin).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (book != null) {
                SmallCover(book)
                Spacer(Modifier.width(16.dp))
            }
            Hero(s.totalOf(bookId), if (first == null) "还没有读过" else "${dateLabel(first, today, withYear = true)}开始读")
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = ScreenMargin, vertical = 14.dp)) {
            Figure("阅读", "${s.perDay(bookId).count { it.value >= 60 }}", "天", Modifier.weight(1f))
            Figure("读到", reads?.get(bookId)?.progress?.let { "${(it * 100).roundToInt()}" } ?: "—", "%", Modifier.weight(1f))
            Figure("最近", last?.let { dateLabel(it, today) } ?: "—", "", Modifier.weight(2f))
        }
        PeriodBar("${year}年", canPrev = first != null && first.year < year, canNext = year < today.year) { year += it }
        val range = remember(year) { periodRange(StatsPeriod.YEAR, LocalDate.of(year, 1, 1)) }
        Column(Modifier.padding(horizontal = ScreenMargin)) {
            TimeChart(s, bookId, StatsPeriod.YEAR, range, today, grid) { grid = it }
        }
    }
}

/**
 * 时长分布：上面一行字说最久的是哪天 / 哪月（点了别的柱就说那一根），右端换图；下面是图。
 * [grid] = true 画日历 / 热力图，false 画柱，null = 这个视图只有柱状图、不给换。
 */
@Composable
private fun TimeChart(s: ReadingStats, bookId: String?, period: StatsPeriod, range: ClosedRange<LocalDate>, today: LocalDate, grid: Boolean?, onGrid: (Boolean) -> Unit) {
    val buckets = remember(period, range) { chartBuckets(period, range) }
    val values = remember(s, buckets, bookId) { s.secondsOf(buckets, bookId) }
    val longest = values.indices.maxByOrNull { values[it] }?.takeIf { values[it] >= 60 } ?: -1
    var picked by remember(buckets) { mutableStateOf<Int?>(null) }
    val marked = picked ?: longest
    Row(Modifier.fillMaxWidth().height(CaptionRowHeight), verticalAlignment = Alignment.CenterVertically) {
        if (grid == true) {
            HeatLegend()
        } else if (marked >= 0) {
            Box(Modifier.padding(end = 6.dp).size(10.dp).background(StatsOrange))
            val what = if (marked == longest) "${buckets[marked].name}读得最久" else buckets[marked].name
            Text("$what · ${formatDuration(values[marked])}", fontSize = InkType.Caption)
        }
        Spacer(Modifier.weight(1f))
        if (grid != null) {
            // 字形靠右：右缘贴着 24dp 边距线
            Box(Modifier.size(CaptionRowHeight).clickable { onGrid(!grid) }, contentAlignment = Alignment.CenterEnd) {
                Image(
                    painterResource(if (grid) R.drawable.ic_bars else R.drawable.ic_calendar),
                    if (grid) "换成柱状图" else "换成日历", Modifier.size(24.dp),
                )
            }
        }
    }
    when {
        grid != true -> {
            val now = today.toEpochDay()
            BarChart(buckets, values, marked, current = buckets.indexOfFirst { now in it.start..it.end }) { picked = if (it == picked) null else it }
        }
        period == StatsPeriod.MONTH -> MonthCalendar(range.start, s.perDay(bookId), today)
        else -> YearHeatmap(range.start.year, s.perDay(bookId), today)
    }
}

private val CaptionRowHeight = 44.dp
private val PeriodBarHeight = 48.dp
private val FigureLine = 28.sp

@Composable
private fun PeriodTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxHeight().clickable(onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = InkType.Control, textDecoration = if (selected) TextDecoration.Underline else null)
    }
}

/** 「‹ 2026年12月 ›」；翻不动的方向箭头画成描边灰、点了不动。 */
@Composable
private fun PeriodBar(label: String, canPrev: Boolean, canNext: Boolean, onShift: (Int) -> Unit) {
    Row(Modifier.height(PeriodBarHeight).padding(horizontal = ScreenMargin - BarIconInset), verticalAlignment = Alignment.CenterVertically) {
        Chevron(forward = false, enabled = canPrev) { onShift(-1) }
        Text(label, fontSize = InkType.Title, fontWeight = FontWeight.Medium)
        Chevron(forward = true, enabled = canNext) { onShift(1) }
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

/** 「3 小时 20 分钟」：数字大、单位小。 */
private fun durationText(seconds: Int, unit: SpanStyle): AnnotatedString = buildAnnotatedString {
    val minutes = seconds / 60
    if (minutes >= 60) {
        append("${minutes / 60}")
        withStyle(unit) { append(" 小时 ") }
    }
    if (minutes < 60 || minutes % 60 != 0) {
        append("${minutes % 60}")
        withStyle(unit) { append(" 分钟") }
    }
}

@Composable
private fun Hero(seconds: Int, note: String) {
    Column {
        Text(durationText(seconds, SpanStyle(fontSize = InkType.Body)), fontSize = InkType.Hero, fontWeight = FontWeight.Medium, maxLines = 1)
        Text(note, fontSize = InkType.Caption, color = SecondaryInk, maxLines = 1)
    }
}

@Composable
private fun Figure(label: String, value: String, unit: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, fontSize = InkType.Caption, color = SecondaryInk)
        Text(
            buildAnnotatedString {
                append(value)
                withStyle(SpanStyle(fontSize = InkType.Caption)) { append(" $unit") }
            },
            // 日期这种没有单位的按标题字号：汉字和数字同号时显得大一圈
            fontSize = if (unit.isEmpty()) InkType.Title else InkType.Figure, lineHeight = FigureLine, fontWeight = FontWeight.Medium, maxLines = 1,
        )
    }
}

/** 封面 + 一道浅蓝横条，长短按这段时间读得最久的那本等比（[fraction]），时长和书名写在条上。 */
@Composable
private fun BookRow(book: Book, seconds: Int, fraction: Float, height: Dp, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(height).clickable(onClick = onClick).padding(horizontal = ScreenMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallCover(book)
        Column(
            // 末端不描深色的边：书名常比横条长，一道竖线会穿过字
            Modifier.weight(1f).heightIn(min = StatsCoverHeight)
                .drawBehind { drawRect(StatsTint, size = Size(size.width * fraction, size.height)) }
                .padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(durationText(seconds, SpanStyle(fontSize = InkType.Small)), fontSize = InkType.Title, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(book.title, fontSize = InkType.Caption, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
    }
}

@Composable
private fun SmallCover(book: Book) {
    val frame = Modifier.size(StatsCoverWidth, StatsCoverHeight).border(OnePx, EdgeGray)
    val path = book.coverPath
    if (path == null) {
        Box(frame, contentAlignment = Alignment.Center) { Text(book.title.take(1), fontFamily = FontFamily.Serif, fontSize = InkType.Title) }
    } else {
        Image(rememberAsyncImagePainter(statsCoverRequest(LocalContext.current, path)), null, frame, contentScale = ContentScale.Crop)
    }
}

/** 书架缩略图再缩到这里的大小（裁满）。预读和显示用同一个请求，才会命中内存里那一份。 */
internal fun statsCoverRequest(context: Context, path: String): ImageRequest {
    val density = context.resources.displayMetrics.density
    return ImageRequest.Builder(context).data(File(path))
        .size((StatsCoverWidth.value * density).roundToInt(), (StatsCoverHeight.value * density).roundToInt())
        .scale(Scale.FILL).precision(Precision.EXACT).build()
}

private fun periodLabel(period: StatsPeriod, range: ClosedRange<LocalDate>, today: LocalDate): String {
    val a = range.start
    val b = range.endInclusive
    return when (period) {
        StatsPeriod.TOTAL -> "全部"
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
