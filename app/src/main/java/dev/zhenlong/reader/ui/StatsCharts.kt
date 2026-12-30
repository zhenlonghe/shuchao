package dev.zhenlong.reader.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.zhenlong.reader.data.AXIS_STEPS
import dev.zhenlong.reader.data.ChartBucket
import dev.zhenlong.reader.data.WEEKDAY_NAMES
import dev.zhenlong.reader.data.axisStep
import dev.zhenlong.reader.data.formatDuration
import dev.zhenlong.reader.data.formatShort
import dev.zhenlong.reader.data.heatLevel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** 柱状图和月历同高。 */
private val ChartHeight = 196.dp
private val CellGap = 2.dp
private val MaxBarWidth = 36.dp
private val AxisWidth = 36.dp
/** 不超过这么多根柱就把数直接写在柱顶，不画刻度；再多写不下，改用右边的刻度。 */
private const val LABELED_BARS = 12

/**
 * 柱状图：蓝柱，[marked] 那一根是橙色（最久的，或者点中的），[current] = 今天 / 本月，柱下标签加粗。
 * 点一根 = [onPick]，它是多少由图上面那行字说。
 */
@Composable
internal fun BarChart(buckets: List<ChartBucket>, values: List<Int>, marked: Int, current: Int, onPick: (Int) -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = InkType.PageChrome, color = SecondaryInk)
    val labeled = buckets.size <= LABELED_BARS
    val max = values.maxOrNull() ?: 0
    val axisWidth = if (labeled) 0.dp else AxisWidth
    val onePx = OnePx
    Canvas(
        Modifier.fillMaxWidth().height(ChartHeight)
            .semantics {
                contentDescription = buckets.indices.filter { values[it] >= 60 }.joinToString("，") { "${buckets[it].name} ${formatDuration(values[it])}" }
            }
            .pointerInput(buckets, values) {
                detectTapGestures { at ->
                    val i = (at.x / ((size.width - axisWidth.toPx()) / buckets.size)).toInt()
                    if (i in buckets.indices && values[i] >= 60) onPick(i)
                }
            },
    ) {
        val line = onePx.toPx()
        val text = measurer.measure("0", style).size.height
        val top = text + 4.dp.toPx()                         // 柱顶的数 / 最上面那道刻度的字
        val base = size.height - text - 6.dp.toPx()          // 基线；下面是标签
        val plotRight = size.width - axisWidth.toPx()
        val slot = plotRight / buckets.size
        val step = axisStep(max)
        val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))
        val full = if (labeled) max.coerceAtLeast(1) else step * AXIS_STEPS
        if (!labeled) for (i in 1..AXIS_STEPS) {
            val y = base - (base - top) * i / AXIS_STEPS
            drawLine(EdgeGray, Offset(0f, y), Offset(plotRight, y), line, pathEffect = dash)   // 虚线：实线三道比柱子还抢眼
            val tick = measurer.measure(formatShort(step * i), style)
            drawText(tick, topLeft = Offset(size.width - tick.size.width, y - tick.size.height / 2f))
        }
        val barWidth = minOf(slot * 0.68f, MaxBarWidth.toPx())
        val corner = CornerRadius(minOf(4.dp.toPx(), barWidth / 3))
        buckets.forEachIndexed { i, bucket ->
            val cx = slot * (i + 0.5f)
            val v = values[i]
            if (v >= 60) {
                val y = base - ((base - top) * v / full).coerceAtLeast(2.dp.toPx())
                val bar = RoundRect(Rect(cx - barWidth / 2, y, cx + barWidth / 2, base), topLeft = corner, topRight = corner)
                drawPath(Path().apply { addRoundRect(bar) }, if (i == marked) StatsOrange else StatsBlue)
                if (labeled) {
                    val t = measurer.measure(formatShort(v), style)
                    drawText(t, topLeft = Offset(cx - t.size.width / 2f, y - t.size.height - 2.dp.toPx()))
                }
            }
            if (bucket.label != null) {
                val t = measurer.measure(bucket.label, if (i == current) style.copy(color = Color.Black, fontWeight = FontWeight.Bold) else style)
                drawText(t, topLeft = Offset((cx - t.size.width / 2f).coerceAtLeast(0f), size.height - t.size.height))
            }
        }
        drawRect(EdgeGray, Offset(0f, base), Size(plotRight, line))
    }
}

/** 月历：一行一周（周一起），每天一格按时长深浅着色、左上角写日期；今天的日期加粗，还没到的日子只写灰字。总高和柱状图一样，切换时下面的书单不动。 */
@Composable
internal fun MonthCalendar(first: LocalDate, perDay: Map<Long, Int>, today: LocalDate) {
    val start = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val last = first.with(TemporalAdjusters.lastDayOfMonth())
    val weeks = (ChronoUnit.DAYS.between(start, last) / 7 + 1).toInt()
    Column(Modifier.fillMaxWidth().height(ChartHeight)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            WEEKDAY_NAMES.forEach { Text(it, Modifier.weight(1f), fontSize = InkType.Small, color = SecondaryInk) }
        }
        for (w in 0 until weeks) {
            Row(Modifier.fillMaxWidth().weight(1f).padding(bottom = CellGap), horizontalArrangement = Arrangement.spacedBy(CellGap)) {
                for (d in 0 until 7) {
                    val date = start.plusDays((w * 7 + d).toLong())
                    val cell = Modifier.weight(1f).fillMaxHeight()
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
    }
}

/**
 * GitHub 式全年热力图：一列一周（周一起），一行一个星期几；左边标「一 三 五」，上面在每月第一周标月份。
 * 一年 53–54 列，格子边长按宽度算（本机约 8dp）。没读的日子白底细边，今天之后的不画。
 */
@Composable
internal fun YearHeatmap(year: Int, perDay: Map<Long, Int>, today: LocalDate) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = InkType.PageChrome, color = SecondaryInk)
    val jan1 = LocalDate.of(year, 1, 1)
    val firstMonday = jan1.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val dec31 = LocalDate.of(year, 12, 31)
    val weeks = (ChronoUnit.DAYS.between(firstMonday, dec31) / 7 + 1).toInt()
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
}

/** 「少 □■■■■ 多」；档位见 [heatLevel]。 */
@Composable
internal fun HeatLegend() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("少", fontSize = InkType.Small, color = SecondaryInk)
        HeatLevels.forEachIndexed { level, color ->
            Box(
                Modifier.padding(start = if (level == 0) 6.dp else CellGap).size(10.dp)
                    .then(if (level == 0) Modifier.border(OnePx, EdgeGray) else Modifier.background(color)),
            )
        }
        Text("多", Modifier.padding(start = 6.dp), fontSize = InkType.Small, color = SecondaryInk)
    }
}
