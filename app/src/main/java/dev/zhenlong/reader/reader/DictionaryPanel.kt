package dev.zhenlong.reader.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.zhenlong.reader.dict.DictEntry
import dev.zhenlong.reader.ui.EdgeGray
import dev.zhenlong.reader.ui.InkType
import dev.zhenlong.reader.ui.OnePx
import dev.zhenlong.reader.ui.PageScrollbar
import dev.zhenlong.reader.ui.ScreenMargin
import dev.zhenlong.reader.ui.SecondaryInk
import dev.zhenlong.reader.ui.verticalPageSwipe

/** 查词结果，连同查的是哪个选区：选区变了 / 没了，面板跟着消失。 */
internal class LookupResult(val selection: Selection, val query: String, val entries: List<DictEntry>)

private const val PANEL_FRACTION = 0.42f
private val PanelPaddingV = 16.dp

/**
 * 查词面板（用户 2026-12-10）：白底整宽，占屏高 [PANEL_FRACTION]；选区在上半屏就放在底部，否则放在顶上，不挡住查的词。
 * 朝正文那一边一道 [EdgeGray] 细线（同书架长按菜单）。释义长了不滚动，按整行分屏：上下滑 / 点右边距的滚动提示条翻屏。
 * 整段释义先用 TextMeasurer 排好再画，第一帧就是按整行裁好的样子，墨水屏只刷一次。
 * 面板自己吃掉所有点按；点面板外面 / 返回键 / 翻页 = 取消选区，面板随之消失。
 */
@Composable
internal fun DictionaryPanel(result: LookupResult, margins: PaddingValues) {
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val s = result.selection
        val atTop = with(density) {
            val originY = HeaderHeight.toPx() + margins.calculateTopPadding().toPx()
            val top = s.layout.caretAt(s.page, s.start, end = false)?.top ?: 0f
            val bottom = s.layout.caretAt(s.page, s.end, end = true)?.bottom ?: top
            originY + (top + bottom) / 2 > constraints.maxHeight / 2f
        }
        Column(
            Modifier.align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter)
                .fillMaxWidth().height(maxHeight * PANEL_FRACTION).background(Color.White)
                .pointerInput(Unit) { detectTapGestures() },
        ) {
            if (!atTop) Box(Modifier.fillMaxWidth().height(OnePx).background(EdgeGray))
            PagedDefinition(result, Modifier.weight(1f))
            if (atTop) Box(Modifier.fillMaxWidth().height(OnePx).background(EdgeGray))
        }
    }
}

@Composable
private fun PagedDefinition(result: LookupResult, modifier: Modifier) {
    val text = remember(result) { definitionText(result.entries, result.query) }
    val measurer = rememberTextMeasurer()
    var page by remember(result) { mutableIntStateOf(0) }
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = PanelPaddingV)) {
        val margin = with(LocalDensity.current) { ScreenMargin.roundToPx() }
        val width = (constraints.maxWidth - 2 * margin).coerceAtLeast(1)
        val layout = remember(text, width) { measurer.measure(text, DefinitionStyle, constraints = Constraints(maxWidth = width)) }
        val starts = remember(layout, constraints.maxHeight) { pageStarts(layout, constraints.maxHeight) }
        val p = page.coerceIn(0, starts.size - 1)
        val turn = { delta: Int -> page = (p + delta).coerceIn(0, starts.size - 1) }
        val top = starts[p]
        val bottom = starts.getOrNull(p + 1) ?: layout.size.height.toFloat()
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(ScreenMargin))
            Canvas(
                Modifier.weight(1f).fillMaxHeight()
                    .verticalPageSwipe(p, starts.size, onTurn = turn)
                    .semantics { contentDescription = text.text },
            ) {
                clipRect(bottom = bottom - top) { translate(top = -top) { drawText(layout) } }
            }
            if (starts.size > 1) {
                PageScrollbar(p, starts.size, Modifier.width(ScreenMargin).fillMaxHeight(), onTurn = turn)
            } else {
                Box(Modifier.width(ScreenMargin))
            }
        }
    }
}

private val DefinitionStyle = TextStyle(color = Color.Black, fontSize = InkType.Body, lineHeight = 26.sp)

/** 每屏从哪个 y 开始：按整行切，一行不跨两屏。 */
private fun pageStarts(layout: TextLayoutResult, height: Int): List<Float> {
    val starts = mutableListOf(0f)
    for (line in 0 until layout.lineCount) {
        val lineTop = layout.getLineTop(line)
        if (layout.getLineBottom(line) - starts.last() > height && lineTop > starts.last()) starts += lineTop
    }
    return starts
}

/**
 * 一段释义：词头（加粗，跳转来的前面灰字写「went →」）+ 读音（灰）；只有一个读音就和词头同一行，多个就各占一行、下面列各自的义项。
 * 汉字的义项编号，英文的本来就带词性（「n. 赛跑」），不编号。
 */
private fun definitionText(entries: List<DictEntry>, query: String): AnnotatedString = buildAnnotatedString {
    val gray = SpanStyle(color = SecondaryInk)
    if (entries.isEmpty()) {
        withStyle(gray) { append("词典里没有「${query.trim()}」") }
        return@buildAnnotatedString
    }
    entries.forEachIndexed { i, e ->
        if (i > 0) withStyle(ParagraphStyle(lineHeight = 12.sp)) { append(" ") }   // 词条之间空小半行
        withStyle(ParagraphStyle()) {
            e.via?.let { withStyle(gray) { append("$it → ") } }
            withStyle(SpanStyle(fontSize = InkType.Title, fontWeight = FontWeight.Bold)) { append(e.headword) }
            fun pron(p: String) = if (e.chinese) p else "/$p/"
            val single = e.readings.size == 1
            if (single) e.readings[0].pron?.let { withStyle(gray) { append("　" + pron(it)) } }
            for (r in e.readings) {
                if (!single && r.pron != null) {
                    append("\n")
                    withStyle(gray) { append(pron(r.pron)) }
                }
                r.senses.forEachIndexed { n, sense ->
                    append("\n")
                    if (e.chinese && r.senses.size > 1) append("${n + 1}. ")
                    append(sense)
                }
            }
        }
    }
}
