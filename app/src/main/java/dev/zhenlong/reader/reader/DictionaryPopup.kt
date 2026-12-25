package dev.zhenlong.reader.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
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
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.zhenlong.reader.dict.DictEntry
import dev.zhenlong.reader.ui.InkType
import dev.zhenlong.reader.ui.OnePx
import dev.zhenlong.reader.ui.PageScrollbar
import dev.zhenlong.reader.ui.SecondaryInk
import dev.zhenlong.reader.ui.verticalPageSwipe
import kotlin.math.roundToInt

/** 查词结果，连同查的是哪个选区：选区变了 / 没了，小窗跟着消失。 */
internal class LookupResult(val selection: Selection, val query: String, val entries: List<DictEntry>)

/** 脚注：[selection] = 注号在哪儿，[text] = 注释，一行一段。 */
internal class NoteResult(val selection: Selection, val text: String)

private val PopupMaxWidth = 340.dp
private val PopupMaxHeight = 300.dp
private val PopupEdge = 12.dp        // 离屏幕边至少留这么多
private val PopupPaddingH = 18.dp    // 右边这一条同时放滚动提示条
private val PopupPaddingV = 14.dp
private val PopupCorner = 8.dp
private val TailWidth = 16.dp
private val TailHeight = 8.dp
private val TailGap = 4.dp           // 尖角离字（和波浪线）的距离

/**
 * 查词小窗（用户 2026-12-23，取代半屏面板）：贴着查的词，一个尖角指着它；白底 1px 黑框，不画阴影（同颜色条）。
 * 高度跟着释义走，最高 [PopupMaxHeight]；放在词的下方，放不下而上方更宽裕就放上方。
 * 释义长了不滚动，按整行分屏：上下滑 / 点右边的滚动提示条翻屏。整段先用 TextMeasurer 排好再画，第一帧就是最终样子，墨水屏只刷一次。
 * 小窗自己吃掉所有点按；点外面 / 返回键 / 翻页 = 取消选区，小窗随之消失。
 */
@Composable
internal fun DictionaryPopup(result: LookupResult, margins: PaddingValues) =
    WordPopup(result.selection, remember(result) { definitionText(result.entries, result.query) }, margins)

/** 脚注小窗：和查词同一个窗，指着注号。 */
@Composable
internal fun NotePopup(result: NoteResult, margins: PaddingValues) = WordPopup(result.selection, remember(result) { noteText(result.text) }, margins)

@Composable
private fun WordPopup(selection: Selection, text: AnnotatedString, margins: PaddingValues) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screenWidth = constraints.maxWidth
        val screenHeight = constraints.maxHeight
        val width = with(density) { PopupMaxWidth.roundToPx().coerceAtMost(screenWidth - 2 * PopupEdge.roundToPx()) }
        val layout = remember(text, width) {
            val inner = with(density) { width - 2 * PopupPaddingH.roundToPx() }
            measurer.measure(text, DefinitionStyle, constraints = Constraints(maxWidth = inner.coerceAtLeast(1)))
        }
        val place = remember(selection, layout, margins, screenHeight) { density.place(selection, margins, layout, width, screenWidth, screenHeight) }
        var page by remember(text) { mutableIntStateOf(0) }
        val starts = place.starts
        val p = page.coerceIn(0, starts.size - 1)
        val turn = { delta: Int -> page = (p + delta).coerceIn(0, starts.size - 1) }

        Box(
            Modifier.offset { IntOffset(place.x, place.y) }
                .size(with(density) { width.toDp() }, with(density) { place.height.toDp() })
                .background(Color.White, place.shape).border(OnePx, Color.Black, place.shape)
                .pointerInput(Unit) { detectTapGestures() },
        ) {
            Canvas(
                Modifier.fillMaxSize()
                    .verticalPageSwipe(p, starts.size, onTurn = turn)
                    .semantics { contentDescription = text.text },
            ) {
                val top = starts[p]
                val bottom = starts.getOrNull(p + 1) ?: layout.size.height.toFloat()
                translate(PopupPaddingH.toPx(), place.bodyTop + PopupPaddingV.toPx()) {
                    clipRect(right = layout.size.width.toFloat(), bottom = bottom - top) { translate(top = -top) { drawText(layout) } }
                }
            }
            if (starts.size > 1) {
                with(density) {
                    PageScrollbar(
                        p, starts.size,
                        Modifier.offset { IntOffset(width - PopupPaddingH.roundToPx(), (place.bodyTop + PopupPaddingV.toPx()).roundToInt()) }
                            .size(PopupPaddingH, place.textHeight.toDp()),
                        onTurn = turn,
                    )
                }
            }
        }
    }
}

/** 小窗的位置（屏幕像素）：[y] / [height] 含尖角，[bodyTop] = 框本身从小窗上沿往下多少（尖角朝上时让出尖角）；[starts] 见 [pageStarts]。 */
private class PopupPlace(val x: Int, val y: Int, val height: Int, val bodyTop: Float, val textHeight: Float, val starts: List<Float>, val shape: Shape)

private fun Density.place(s: Selection, margins: PaddingValues, layout: TextLayoutResult, width: Int, screenWidth: Int, screenHeight: Int): PopupPlace {
    val originX = margins.calculateLeftPadding(LayoutDirection.Ltr).toPx()
    val originY = HeaderHeight.toPx() + margins.calculateTopPadding().toPx()
    val start = s.layout.caretAt(s.page, s.start, end = false)
    // 划线可能跨页（换了字号）：末尾不在这一页时就指着开头那行
    val end = s.layout.caretAt(s.page, s.end, end = true) ?: start
    val wordTop = originY + (start ?: end)?.top.let { it ?: 0f }
    val wordBottom = originY + (end?.bottom ?: 0f)
    val edge = PopupEdge.toPx()
    val gap = TailGap.toPx() + TailHeight.toPx()
    val padding = 2 * PopupPaddingV.toPx()

    val roomBelow = screenHeight - edge - wordBottom - gap
    val roomAbove = wordTop - gap - edge
    val wanted = (layout.size.height + padding).coerceAtMost(PopupMaxHeight.toPx())
    val below = roomBelow >= wanted || roomBelow >= roomAbove
    val room = wanted.coerceAtMost(if (below) roomBelow else roomAbove)
    val starts = pageStarts(layout, room - padding)
    // 框高收到最长的那一屏：整行切完剩下的零头不留白
    val textHeight = starts.indices.maxOf { (starts.getOrNull(it + 1) ?: layout.size.height.toFloat()) - starts[it] }
    val body = textHeight + padding

    // 尖角指着词的中间；词折成两行时，在下方就指着后半截、在上方就指着前半截
    val sameLine = start != null && end != null && start.top == end.top
    val center = originX + when {
        start == null || end == null -> (start ?: end)?.x ?: 0f
        sameLine -> (start.x + end.x) / 2
        below -> end.x / 2
        else -> (start.x + screenWidth - 2 * originX) / 2
    }
    val x = (center - width / 2).coerceIn(edge, (screenWidth - edge - width).coerceAtLeast(edge)).roundToInt()
    val reach = PopupCorner.toPx() + TailWidth.toPx() / 2
    val tail = (center - x).coerceIn(reach, width - reach)
    val height = (body + TailHeight.toPx()).roundToInt()
    return PopupPlace(
        x = x,
        y = (if (below) wordBottom + TailGap.toPx() else wordTop - TailGap.toPx() - height).roundToInt(),
        height = height,
        bodyTop = if (below) TailHeight.toPx() else 0f,
        textHeight = textHeight,
        starts = starts,
        shape = BubbleShape(tail, up = below),
    )
}

/** 圆角框 + 一个尖角：[tail] = 尖角中心的 x，[up] = 朝上（框在词的下方）。 */
private class BubbleShape(private val tail: Float, private val up: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val h = TailHeight.toPx()
        val half = TailWidth.toPx() / 2
        val body = if (up) Rect(0f, h, size.width, size.height) else Rect(0f, 0f, size.width, size.height - h)
        val box = Path().apply { addRoundRect(RoundRect(body, CornerRadius(PopupCorner.toPx()))) }
        val root = if (up) body.top + 1 else body.bottom - 1   // 伸进框里一点，合并后没有接缝
        val tip = Path().apply {
            moveTo(tail - half, root)
            lineTo(tail, if (up) 0f else size.height)
            lineTo(tail + half, root)
            close()
        }
        Outline.Generic(Path.combine(PathOperation.Union, box, tip))
    }
}

private val DefinitionStyle = TextStyle(color = Color.Black, fontSize = InkType.Control)

/** 每屏从哪个 y 开始：按整行切，一行不跨两屏。 */
private fun pageStarts(layout: TextLayoutResult, height: Float): List<Float> {
    val starts = mutableListOf(0f)
    for (line in 0 until layout.lineCount) {
        val lineTop = layout.getLineTop(line)
        if (layout.getLineBottom(line) - starts.last() > height && lineTop > starts.last()) starts += lineTop
    }
    return starts
}

private fun noteText(text: String): AnnotatedString = buildAnnotatedString {
    val style = ParagraphStyle(lineHeight = SenseLine, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
    text.split('\n').forEach { withStyle(style) { append(it) } }
}

/**
 * 一段释义，一行一个段落：词头（加粗，跳转来的前面灰字写「went →」）+ 读音（灰）；只有一个读音就和词头同一行，多个就各占一行、下面列各自的义项。
 * 汉字的义项编号，英文的本来就带词性（「n. 赛跑」），不编号；例句、书证、近义词是缩进的灰色小字。另一本词典的内容前面标出处。
 */
private fun definitionText(entries: List<DictEntry>, query: String): AnnotatedString = buildAnnotatedString {
    val gray = SpanStyle(color = SecondaryInk)
    val note = SpanStyle(color = SecondaryInk, fontSize = InkType.Caption)
    fun line(height: TextUnit, indent: TextUnit = 0.sp, content: AnnotatedString.Builder.() -> Unit) {
        // 每行（段）都占满行高：默认会削掉段落首尾行的行距，一行一段的话全挤在一起
        val style = ParagraphStyle(
            lineHeight = height,
            textIndent = TextIndent(indent, indent),
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        )
        withStyle(style) { content() }
    }
    if (entries.isEmpty()) {
        line(SenseLine) { withStyle(gray) { append("词典里没有「${query.trim()}」") } }
        return@buildAnnotatedString
    }
    entries.forEachIndexed { i, e ->
        if (i > 0) line(12.sp) { append(" ") }   // 词条之间空小半行
        fun pron(p: String) = if (e.chinese) p else "/$p/"
        val single = e.readings.mapNotNull { it.pron }.distinct().singleOrNull()   // 两本词典读音一样也算一个
        line(26.sp) {
            e.via?.let { withStyle(gray) { append("$it → ") } }
            withStyle(SpanStyle(fontSize = InkType.Title, fontWeight = FontWeight.Bold)) { append(e.headword) }
            single?.let { withStyle(gray) { append("　" + pron(it)) } }
        }
        var source: String? = null
        for (r in e.readings) {
            if (r.source != null && r.source != source) line(NoteLine) { withStyle(SpanStyle(color = SecondaryInk, fontSize = InkType.Small)) { append(r.source) } }
            source = r.source
            if (single == null && r.pron != null) line(SenseLine) { withStyle(gray) { append(pron(r.pron)) } }
            r.senses.forEachIndexed { n, sense ->
                line(SenseLine) {
                    if (e.chinese && r.senses.size > 1) append("${n + 1}. ")
                    append(sense.text)
                }
                sense.notes.forEach { line(NoteLine, indent = InkType.Control) { withStyle(note) { append(it) } } }
            }
        }
    }
}

private val SenseLine = 23.sp
private val NoteLine = 20.sp
