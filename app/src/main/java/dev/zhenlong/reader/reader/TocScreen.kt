package dev.zhenlong.reader.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import dev.zhenlong.reader.ui.EdgeGray
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import dev.zhenlong.reader.R
import dev.zhenlong.reader.data.Highlight
import dev.zhenlong.reader.data.isLookup
import dev.zhenlong.reader.ui.InkType
import dev.zhenlong.reader.ui.SecondaryInk
import dev.zhenlong.reader.ui.TitleBar
import dev.zhenlong.reader.ui.PageScrollbar
import dev.zhenlong.reader.ui.ScreenMargin
import dev.zhenlong.reader.ui.verticalPageSwipe

// 行高是下限：一屏放得下几行定了之后，余下的高度均分给每一行，列表正好铺到页脚，不在底下空一截
// 行高 ≈ 2.5 倍字号：像书里的目录页那样一屏读得下一大段；整行可点，竖向 42dp 够手指
private val RowHeight = 42.dp
// 划线一行 = 两行摘录 + 间隔 + 一行章名 + 上下各 10dp。文字部分按 sp 算：系统字号放大时行跟着变高，章名不被裁
private val ExcerptLine = 24.sp
private val ChapterLine = 18.sp
private val ExcerptToChapter = 6.dp
private val HighlightRowPadding = 10.dp
private val ListTopGap = 8.dp   // 顶栏和第一行之间多一点，列表自成一组
private val ListBottomGap = 8.dp
private val Indent = 20.dp
private val SeekBarHeight = 56.dp
private val SeekThumbRadius = 9.dp
private val MarkWidth = 4.dp
private val MarkHeight = 10.dp
private val MarkSlot = 5.dp       // 比块宽多 1dp：相邻两块之间露一道白
private val MarkGap = 3.dp
private val MarkTapRange = 10.dp

private enum class TocTab { TOC, EXCERPTS, WORDS }

/** 划线 / 生词列表里的一条：[chapter] 是阅读顺序里的章节序号（排序、跳转用）。 */
internal class HighlightEntry(val highlight: Highlight, val chapter: Int, val chapterTitle: String?)

/**
 * 目录：纯文本、缩进表示层级、整屏分页。[highlights] 不为 null 时（原生文字模式）顶上多一个「划线」页签，
 * 按书中顺序列出摘录，点了跳过去；书里有查过的词时再多一个「生词」（用户 2026-12-30：混在一起会把划线淹没）。[current] 是当前读到的那一项（[currentTocIndex]）：打开时翻到它所在的那一屏，字加粗。
 * [startPages]：每一项的起始页码（[tocStartPages]），淡写在行尾。
 * [highlightPage]：一条划线估在全书第几页，标在进度条上。
 * 目录页签底下是全书进度条（[progress] 不为 null 时）：拖到第几页、松手跳过去——没有目录的书（《老人与海》）靠它快速翻。
 */
@Composable
internal fun TocScreen(
    entries: List<TocEntry>,
    onBack: () -> Unit,
    onPick: (TocEntry) -> Unit,
    current: Int = -1,
    startPages: List<Int?> = emptyList(),
    highlights: List<HighlightEntry>? = null,
    onPickHighlight: (HighlightEntry) -> Unit = {},
    progress: PageInfo? = null,
    onSeek: (Int) -> Unit = {},
    highlightPage: (HighlightEntry) -> Int? = { null },
) {
    var chosenTab by rememberSaveable { mutableStateOf(TocTab.TOC) }
    val (words, excerpts) = remember(highlights) { highlights.orEmpty().partition { it.highlight.isLookup } }
    val tab = if (highlights == null || (chosenTab == TocTab.WORDS && words.isEmpty())) TocTab.TOC else chosenTab
    Column(Modifier.fillMaxSize().background(Color.White)) {
        TitleBar(if (highlights == null) "目录" else null, onBack) {
            if (highlights != null) {
                // 「目录」左边不留内边距，和其他页的标题对齐。几个页签，当前的加下划线（和工具条的模式切换一个说法）
                Tab("目录", tab == TocTab.TOC, startPadding = 0.dp) { chosenTab = TocTab.TOC }
                Tab("划线", tab == TocTab.EXCERPTS) { chosenTab = TocTab.EXCERPTS }
                if (words.isNotEmpty()) Tab("生词", tab == TocTab.WORDS) { chosenTab = TocTab.WORDS }
            }
        }
        when (tab) {
            TocTab.TOC -> {
                Box(Modifier.weight(1f)) { TocList(entries, current, startPages, onPick) }
                if (progress != null && progress.pages > 1) {
                    val marks = remember(excerpts, progress.pages) { excerpts.mapNotNull { h -> highlightPage(h)?.let { SeekMark(it, h) } } }
                    PageSeekBar(progress, marks, onSeek, onPickHighlight)
                }
            }
            TocTab.EXCERPTS -> HighlightList(excerpts, onPickHighlight)
            TocTab.WORDS -> WordList(words, onPickHighlight)
        }
    }
}

@Composable
private fun TocList(entries: List<TocEntry>, current: Int, startPages: List<Int?>, onPick: (TocEntry) -> Unit) {
    if (entries.isEmpty()) {
        Empty("这本书没有目录")
        return
    }
    PagedList(entries.size, RowHeight, initialIndex = current) { i, height ->
        val entry = entries[i]
        Box(
            Modifier.fillMaxWidth().height(height).clickable { onPick(entry) }
                .padding(start = ScreenMargin + Indent * entry.depth, end = ScreenMargin),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row {
                Text(
                    entry.title,
                    Modifier.weight(1f).alignByBaseline(),
                    fontSize = 17.sp,
                    fontWeight = if (i == current) FontWeight.Bold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                startPages.getOrNull(i)?.let { page ->
                    Text(
                        "$page",
                        Modifier.alignByBaseline().padding(start = 16.dp).semantics { contentDescription = "第 $page 页" },
                        fontSize = InkType.Caption,
                        color = SecondaryInk,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 全书进度条：细轨 + 已读段粗黑 + 圆钮（同版式面板的滑块），右边写「页/总页」。拖动时只改滑块和页码（局刷），
 * 松手才跳；点轨道上任一处也算。页码是估算的（[PageEstimator]），落点可能差几页。
 *
 * [marks]：划线标在轨道上方，用划线自己的颜色（用户 2026-12-30）。彩色只有 150ppi，一个彩色像素约 1dp，所以是 4dp 宽的小块、不是细线；
 * 挤在一起的合成一块，取其中最多的颜色。**点**在小块附近就准确跳到那条划线（不经页码估算）；拖动不吸附，想停哪页停哪页。
 */
@Composable
private fun PageSeekBar(progress: PageInfo, marks: List<SeekMark>, onSeek: (Int) -> Unit, onPickHighlight: (HighlightEntry) -> Unit) {
    var dragging by remember { mutableStateOf<Int?>(null) }
    val shown = dragging ?: progress.page
    val pages = progress.pages
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnPick by rememberUpdatedState(onPickHighlight)
    Row(
        Modifier.fillMaxWidth().height(SeekBarHeight).padding(start = ScreenMargin - SeekThumbRadius, end = ScreenMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(
            Modifier.weight(1f).fillMaxHeight()
                .semantics {
                    contentDescription = if (marks.isEmpty()) "全书进度" else "全书进度，${marks.size} 处划线"
                    stateDescription = "第 $shown 页，共 $pages 页"
                    progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 1f..pages.toFloat())
                    setProgress { target -> latestOnSeek(target.roundToInt().coerceIn(1, pages)); true }
                }
                .pointerInput(pages, marks) {
                    val inset = SeekThumbRadius.toPx()
                    fun pageAt(x: Float) = (1 + ((x - inset) / (size.width - inset * 2)) * (pages - 1)).roundToInt().coerceIn(1, pages)
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        var page = pageAt(down.position.x)
                        dragging = page
                        var dragged = false
                        drag(down.id) { change ->
                            if (abs(change.position.x - down.position.x) > viewConfiguration.touchSlop) dragged = true
                            page = pageAt(change.position.x)
                            dragging = page
                            change.consume()
                        }
                        dragging = null
                        fun distance(m: SeekMark) = abs(inset + (size.width - inset * 2) * (m.page - 1) / (pages - 1) - down.position.x)
                        val near = if (dragged) null else marks.minByOrNull(::distance)?.takeIf { distance(it) <= MarkTapRange.toPx() }
                        if (near != null) latestOnPick(near.entry) else latestOnSeek(page)
                    }
                },
        ) {
            val inset = SeekThumbRadius.toPx()
            val y = size.height / 2
            val x = inset + (size.width - inset * 2) * (shown - 1) / (pages - 1)
            drawLine(EdgeGray, Offset(inset, y), Offset(size.width - inset, y), strokeWidth = 1f)
            val slot = MarkSlot.toPx()
            val mark = Size(MarkWidth.toPx(), MarkHeight.toPx())
            marks.groupBy { ((size.width - inset * 2) * (it.page - 1) / (pages - 1) / slot).roundToInt() }.forEach { (i, group) ->
                val color = group.groupingBy { it.entry.highlight.color }.eachCount().maxBy { it.value }.key
                // 在圆钮上方，读到划线那一页时也不被盖住
                drawRect(Color(highlightColor(color)), Offset(inset + i * slot - mark.width / 2, y - inset - MarkGap.toPx() - mark.height), mark)
            }
            drawLine(Color.Black, Offset(inset, y), Offset(x, y), strokeWidth = 2.dp.toPx())
            drawCircle(Color.Black, inset, Offset(x, y))
        }
        // 位数按总页数留宽，拖动时数字变短不让轨道伸缩
        Text(
            "$shown/$pages", Modifier.padding(start = 12.dp).widthIn(min = with(LocalDensity.current) { (InkType.Caption * ("$pages".length * 2 + 1) * 0.6f).toDp() }),
            fontSize = InkType.Caption, textAlign = TextAlign.End,
        )
    }
}

/** 进度条上的一条划线：估算在全书第 [page] 页。 */
private class SeekMark(val page: Int, val entry: HighlightEntry)

@Composable
private fun Tab(label: String, selected: Boolean, startPadding: Dp = 10.dp, onClick: () -> Unit) {
    Box(Modifier.fillMaxHeight().clickable(onClick = onClick).padding(start = startPadding, end = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = InkType.Title, textDecoration = if (selected) TextDecoration.Underline else null)
    }
}

@Composable
private fun Empty(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, fontSize = InkType.Body, textAlign = TextAlign.Center, lineHeight = 26.sp)
    }
}

/** 划线：左边一道划线的颜色，右边两行摘录、下面一行灰色章名。 */
@Composable
private fun HighlightList(items: List<HighlightEntry>, onPick: (HighlightEntry) -> Unit) {
    if (items.isEmpty()) {
        Empty("还没有划线\n长按正文开始划线")
        return
    }
    val textHeight = with(LocalDensity.current) { ExcerptLine.toDp() * 2 + ChapterLine.toDp() } + ExcerptToChapter
    PagedList(items.size, textHeight + HighlightRowPadding * 2) { i, height ->
        val item = items[i]
        Row(
            Modifier.fillMaxWidth().height(height).clickable { onPick(item) }.padding(horizontal = ScreenMargin),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 颜色条和文字块等高
            Box(Modifier.width(4.dp).height(textHeight).background(Color(highlightColor(item.highlight.color))))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.highlight.text.replace('\n', ' '), fontSize = InkType.Body, lineHeight = ExcerptLine, maxLines = 2, overflow = TextOverflow.Ellipsis)
                item.chapterTitle?.let {
                    Text(
                        it, Modifier.padding(top = ExcerptToChapter), fontSize = InkType.Caption, lineHeight = ChapterLine,
                        color = SecondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 生词：一词一行，和目录同样的行高字号，行尾淡写章名；按书中顺序，点了跳到查它的地方。 */
@Composable
private fun WordList(items: List<HighlightEntry>, onPick: (HighlightEntry) -> Unit) {
    PagedList(items.size, RowHeight) { i, height ->
        val item = items[i]
        Box(
            Modifier.fillMaxWidth().height(height).clickable { onPick(item) }.padding(horizontal = ScreenMargin),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row {
                Text(item.highlight.text.replace('\n', ' '), Modifier.alignByBaseline(), fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    item.chapterTitle.orEmpty(),
                    Modifier.weight(1f).alignByBaseline().padding(start = 16.dp),
                    fontSize = InkType.Caption, color = SecondaryInk, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 整屏分页的定高列表：上下滑或点右侧滚动提示条翻屏（SPEC §2.6：列表不滚动）。 */
@Composable
internal fun PagedList(count: Int, minRowHeight: Dp, initialIndex: Int = 0, row: @Composable (index: Int, height: Dp) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val listHeight = maxHeight - ListTopGap - ListBottomGap
        val perPage = (listHeight / minRowHeight).toInt().coerceAtLeast(1)
        val rowHeight = listHeight / perPage
        val pageCount = (count + perPage - 1) / perPage
        var page by remember(count, perPage) { mutableIntStateOf(initialIndex.coerceAtLeast(0) / perPage) }
        val current = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val turn = { delta: Int -> page = (current + delta).coerceIn(0, pageCount - 1) }

        // 页数靠右边距里的滚动提示条（和书架同一个），不再占底部一条页脚
        Box(Modifier.fillMaxSize()) {
            // key 要带上 current：手势协程里的 turn 捕获的是建立时的 current，只带 pageCount 的话永远从第 1 屏算起
            Column(Modifier.fillMaxSize().verticalPageSwipe(current, pageCount) { turn(it) }.padding(top = ListTopGap)) {
                for (i in current * perPage until minOf(count, (current + 1) * perPage)) row(i, rowHeight)
            }
            if (pageCount > 1) {
                PageScrollbar(
                    current, pageCount,
                    Modifier.align(Alignment.TopEnd).padding(top = ListTopGap, bottom = ListBottomGap).width(ScreenMargin).fillMaxHeight(),
                ) { turn(it) }
            }
        }
    }
}

/**
 * 当前读到的目录项：位置不超过 [here] 的最靠后的一项；同一位置有好几项时取靠前的（章名，而不是它下面的第一节——
 * 原版 / 漫画模式不知道锚点在章内哪儿，同一章的各节都算在章首）。[position] 把一项换算成 [tocPosition]，
 * 不在阅读顺序里的给 null。一项都不够格（还在第一项之前）就是 -1。
 */
internal fun currentTocIndex(entries: List<TocEntry>, here: Long, position: (TocEntry) -> Long?): Int {
    var best = -1
    var bestAt = Long.MIN_VALUE
    entries.forEachIndexed { i, entry ->
        val at = position(entry) ?: return@forEachIndexed
        if (at <= here && at > bestAt) { best = i; bestAt = at }
    }
    return best
}

/**
 * 每个目录项的起始页码。[pageOf]（章节，锚点；锚点 null = 章首）不知道锚点在哪一页时给 null：
 * 一章的第一项就按章首算，后面的各节宁可空着——都写成章首那一页是错的。
 */
internal fun tocStartPages(entries: List<TocEntry>, chapterOf: (TocEntry) -> Int?, pageOf: (chapter: Int, anchor: String?) -> Int?): List<Int?> {
    val seen = HashSet<Int>()
    return entries.map { entry ->
        val chapter = chapterOf(entry) ?: return@map null
        val first = seen.add(chapter)
        entry.fragment?.let { pageOf(chapter, it) } ?: if (first) pageOf(chapter, null) else null
    }
}

/** 阅读顺序里的一个位置：先比章节序号，再比章内字符偏移。 */
internal fun tocPosition(chapter: Int, offset: Int = 0): Long = (chapter.toLong() shl 32) or offset.toLong()
