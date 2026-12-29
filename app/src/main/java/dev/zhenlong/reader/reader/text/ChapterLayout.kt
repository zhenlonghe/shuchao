package dev.zhenlong.reader.reader.text

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.text.LineBreakConfig
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.Layout
import android.text.Spannable
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import kotlin.math.roundToInt

/**
 * 正文里的一张图。排版时只需要尺寸（读文件头就够）；位图在翻到那一页之前由引擎解码好塞进 [bitmap]。
 * 小图（外字、行内小图标）跟着文字走；大图独占一行、缩到不超过版心。
 */
class PictureSpan(
    val entry: String,
    private val srcWidth: Int,
    private val srcHeight: Int,
    maxWidth: Int,
    maxHeight: Int,
    textSize: Float,
    density: Float,
) : ReplacementSpan() {
    @Volatile
    var bitmap: Bitmap? = null

    private val inline = srcHeight <= INLINE_MAX_PX
    /** 大图：独占一行、贴着行底画。 */
    val isBlock get() = !inline
    private val fit = minOf(maxWidth.toFloat() / srcWidth, maxHeight.toFloat() / srcHeight)
    private val scale = when {
        inline -> textSize / srcHeight
        srcWidth * density >= maxWidth * 0.5f -> fit      // 插图、封面：铺到版心
        else -> minOf(density, fit)                        // 小图：按网页的 CSS 像素大小
    }
    val width = (srcWidth * scale).roundToInt().coerceAtLeast(1)
    val height = (srcHeight * scale).roundToInt().coerceAtLeast(1)
    private val indent = if (inline) 0 else (maxWidth - width) / 2   // 大图居中

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null && !inline) {
            fm.ascent = -height
            fm.top = -height
            fm.descent = 0
            fm.bottom = 0
        }
        return if (inline) width else indent + width
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val b = bitmap ?: return
        val left = x + indent
        val bottomEdge = if (inline) y.toFloat() + paint.descent() / 2 else bottom.toFloat()
        canvas.drawBitmap(b, null, RectF(left, bottomEdge - height, left + width, bottomEdge), BITMAP_PAINT)
    }

    private companion object {
        const val INLINE_MAX_PX = 48
        val BITMAP_PAINT = Paint(Paint.FILTER_BITMAP_FLAG)
    }
}

/**
 * [start, end) 这一行底下要不要加段距：以 [ParagraphBreak] 标着的换行结尾（段末，不是 `<br>`），
 * 且行里没有大图——大图贴着行底画，加了段距空白会跑到图上面，整页插图还会比版心高。
 */
private fun hasParagraphGap(text: Spanned, start: Int, end: Int): Boolean =
    end > start && text[end - 1] == '\n' &&
        text.getSpans(end - 1, end, ParagraphBreak::class.java).isNotEmpty() &&
        text.getSpans(start, end, PictureSpan::class.java).none { it.isBlock }

/** [start, end) 这一行底下垫多少空白：段距 [gap] + [BreathingSpace] 的几行（一行 = [line]）；不是段末 = 0。 */
private fun spaceBelow(text: Spanned, start: Int, end: Int, gap: Int, line: Int): Int {
    if (!hasParagraphGap(text, start, end)) return 0
    val extra = text.getSpans(end - 1, end, BreathingSpace::class.java).maxOfOrNull { it.lines } ?: 0f
    return gap + (extra * line).roundToInt()
}

/**
 * 每一行的高度。整章挂一个就够：StaticLayout 每排一行都会问它。
 * - 文字行一律按正文字体的度量定高（标题按它的放大倍数）：中文串换了中文字体画（[CjkRun]），
 *   StaticLayout 会按那一段的字体度量算行高——Noto CJK 的上下沿比 Roboto 高出近三成，中文行就比西文行、空行高，
 *   也比行距滑块说的松。统一回正文字体，行距就只由滑块定。有大图的行不动（图自己定高）。
 * - 段末那一行底下垫空白（[spaceBelow]）。
 */
private class LineMetrics(private val gap: Int, private val line: Int, base: TextPaint) : LineHeightSpan {
    private val base = TextPaint(base)
    private val byScale = java.util.concurrent.ConcurrentHashMap<Float, Paint.FontMetricsInt>()

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        val spanned = text as Spanned
        if (spanned.getSpans(start, end, PictureSpan::class.java).none { it.isBlock }) {
            val scale = spanned.getSpans(start, end, RelativeSizeSpan::class.java).maxOfOrNull { it.sizeChange }?.coerceAtLeast(1f) ?: 1f
            val m = byScale.getOrPut(scale) { TextPaint(base).apply { textSize *= scale }.fontMetricsInt }
            fm.top = m.top
            fm.ascent = m.ascent
            fm.descent = m.descent
            fm.bottom = m.bottom
        }
        val space = spaceBelow(spanned, start, end, gap, line)
        fm.descent += space
        fm.bottom += space
    }
}

/** 一段要标出来的文字：章内字符区间 [start, end)，[color] 是 ARGB。涂底色（划线、正在选的选区），或者 [wavy] = 字下一道波浪线（查过的词）。 */
class Mark(val start: Int, val end: Int, val color: Int, val wavy: Boolean = false)

/** 一个字符位置在页上画在哪（版心坐标）：[x] 是字的左 / 右沿，[top] / [bottom] 是这一行字形的上下沿。 */
class Caret(val x: Float, val top: Float, val bottom: Float)

/** 一章排好版、分好页的结果。 */
class ChapterLayout(
    val chapter: Int,
    val content: ChapterText,
    paint: TextPaint,
    width: Int,
    private val pageHeight: Int,
    lineHeight: Float,
    /**
     * 只排到这里（必须落在段首）。段落各自断行，前面每一行和整章排出来的一样，分页也一样——
     * 只有最后两页例外：最后一行没有行距（StaticLayout 不给末行加），会让它和上一页的分界不同。所以这两页不算进 [pages]。
     */
    upTo: Int = content.text.length,
    /**
     * 从第 [firstPage] 页排起，这一页从 [pageStart] 这个字开始（上次读到的那一页，见 [PageHint]），[from] 是它所在段的段首。
     * 分页是从每页第一行往下贪心装的，只看这一行和后面的行，所以从这一页往后的分页和整章排出来的一样。
     */
    from: Int = 0,
    private val pageStart: Int = from,
    private val firstPage: Int = 0,
    /** 整章的页数，已知的话（[PageHint]）。 */
    private val knownPages: Int? = null,
) {
    private companion object {
        const val MAX_JUSTIFY = 0.25f   // 差超过版心 1/4 的中文行不另加字距（下一个词太长挤下去的，硬拉会很稀）
        /**
         * 断行时空格按收窄 0.05em 量（常见西文字体的空格 ≈ 0.25em，即最窄压到 80%，同 InDesign 的默认词距下限）：
         * 断行可以把一行排得稍紧，而不是只能把放不下的词挤到下一行、留下一行稀的。画的时候按行补回来（[justification]）
         */
        const val WORD_SHRINK_EM = 0.05f
        const val UNTRUSTED_PAGES = 2
        const val WAVE_STROKE_EM = 0.07f
        const val WAVE_AMPLITUDE_EM = 0.05f
        const val WAVE_LENGTH_EM = 0.36f
        val NOT_JUSTIFIED = Justify(0f, 0f, 0f, IntArray(0))
        const val OPENING = "「『（《〈“‘【〔〖［｛"
    }

    // 行距滑块是 CSS 的含义（行高 = 字号 × 倍数）；StaticLayout 的倍数却是乘在字体的自然行高上的，要换算
    private val spacing = lineHeight * paint.textSize / (paint.fontMetrics.descent - paint.fontMetrics.ascent)

    /**
     * 段距 = 行距（行与行之间的空白，行高 − 字号）× 1.5：段末那一行底下多垫半个行距，随行距滑块等比变。
     * 垫在行的 descent 上，StaticLayout 之后还会把它乘上 [spacing]，所以先除掉。
     */
    private val paragraphGap = ((lineHeight - 1f) * paint.textSize * 0.5f / spacing).roundToInt()

    /** 一行的高度，同样是乘 [spacing] 之前的（= 字体的自然行高）。 */
    private val naturalLine = (paint.fontMetrics.descent - paint.fontMetrics.ascent).roundToInt()

    /** 排版用的词距（负的，见 [WORD_SHRINK_EM]）；画的时候在它上面加每行的 [Justify.space]。 */
    private val baseWordSpacing = -WORD_SHRINK_EM * paint.textSize

    // ChapterText 每次排版都是新解析出来的，直接挂上，不复制整章
    init {
        paint.wordSpacing = baseWordSpacing
        val text = content.text
        // 同一份 ChapterText 先排前半截、再排整章（见 [upTo]）：只挂一次，挂两个段距会垫两遍
        if (text is Spannable && text.getSpans(0, text.length, LineMetrics::class.java).isEmpty()) {
            text.setSpan(LineMetrics(paragraphGap, naturalLine, paint), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
    }

    /** 整章都排了。否则只排了 [from, upTo)（长章节开书先出第一屏，见 [TextEngine]），末尾两页不算数。 */
    val complete = from == 0 && upTo >= content.text.length

    /**
     * 断字按画笔的语言（[TextEngine] 定：西文章节 = 书的语言）；频度用 FULL——系统文档说它是给连续正文的，
     * NORMAL 是给聊天短句的保守值。两端对齐的窄版心不断字，词距会忽大忽小（Bringhurst 2.4）。
     * 不开 StaticLayout 的两端对齐（INTER_WORD）：开了的话最优断行允许把空格压到 2/3，真机上它宁可把一行压得词都粘在一起
     * （《老人与海》「open door. The old man leaned…」）也不断字。对齐由画的时候做（[justification]），空格的压缩量自己定（[WORD_SHRINK_EM]）。
     * 中文章节用严格的避头尾（ICU strict：「々」「〜」、小假名等也不放行首），API 33 起才有。
     */
    val layout: StaticLayout = StaticLayout.Builder.obtain(content.text, from, upTo.coerceAtMost(content.text.length), paint, width)
        .setLineSpacing(0f, spacing)
        .setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_FULL)
        .setJustificationMode(LineBreaker.JUSTIFICATION_MODE_NONE)
        .setIncludePad(false)
        .apply {
            if (content.cjk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setLineBreakConfig(LineBreakConfig.Builder().setLineBreakStyle(LineBreakConfig.LINE_BREAK_STYLE_STRICT).build())
            }
        }
        .build()

    /** 第 [line] 行底下段距、停顿占的高度（StaticLayout 把垫进去的乘过 [spacing]）；分页、居中时不算内容。 */
    private fun gapBelow(line: Int): Int =
        (spaceBelow(content.text, layout.getLineStart(line), layout.getLineEnd(line), paragraphGap, naturalLine) * spacing).roundToInt()

    /** 第 [line] 行内容的下沿：行底减去段距。 */
    private fun contentBottom(line: Int) = layout.getLineBottom(line) - gapBelow(line)

    /** [pageStart] 在这次排版里正好是一行的开头（参数变了的话不是，这次部分排版作废）。 */
    private val firstLine = layout.getLineForOffset(pageStart).takeIf { layout.getLineStart(it) == pageStart }

    private val pagination = firstLine?.let(::paginate)

    /** 每页的第一行（下标 = 页号 − [firstPage]）；最后多放一个哨兵 = 总行数。 */
    private val pageStarts: IntArray = pagination?.first ?: intArrayOf(0, 0)

    /** 每页按版心装满的话最后一行是哪行（避寡行 / 孤行、标题挪页之前）：算 [topInset] 用，挪过行的页和装满的页上沿对齐。 */
    private val pageFills: IntArray = pagination?.second ?: intArrayOf(0)

    /** 可以显示的页（算数的页）。整章排完时 = 0 until 整章页数。 */
    private val trusted = if (complete) pageStarts.size - 1 else (pageStarts.size - 1 - UNTRUSTED_PAGES).coerceAtLeast(0)
    val pages: IntRange = firstPage until firstPage + trusted

    /** 整章的页数；没排完又不知道 = null。 */
    val knownPageCount: Int? = if (complete) trusted else knownPages

    /** 没排完时：排好的部分到哪个字为止（第一个不算数的页从这里开始）。 */
    val coveredEnd: Int get() = if (complete) content.text.length else layout.getLineStart(pageStarts[trusted])

    /** [offset] 落在排好的页里。 */
    fun covers(offset: Int): Boolean = complete || (trusted > 0 && offset >= pageStart && offset < coveredEnd)

    /** 估全书页码用：没排完又不知道整章页数的，按已排部分的密度推算。 */
    val estimatedPageCount: Int
        get() = knownPageCount ?: maxOf(pages.last + 2, firstPage + (trusted.toDouble() * (content.text.length - pageStart) / (coveredEnd - pageStart).coerceAtLeast(1)).toInt())

    /** 页号 → [pageStarts] 的下标。 */
    private fun local(page: Int) = (page - firstPage).coerceIn(0, (trusted - 1).coerceAtLeast(0))

    /**
     * 从第 [firstLine] 行起逐页往下装满，再按版式规矩把分页处往前挪（下一页从挪下去的那行开始）：
     * - 寡行（widow）：一段的最后一行不单独落在下一页页首——从这页挪一行下去，这页至少留两行；只有两行可留就整段挪下去
     * - 孤行（orphan）：一段的第一行不单独留在页底——挪到下一页
     * - 标题不落在页底
     * 页底因此可能空一行（Bringhurst 2.4.8–2.4.9；clreq 也要求避免段末一行单独成页首）。
     * @return 每页第一行（末尾加哨兵 = 总行数）、每页装满时的最后一行
     */
    private fun paginate(firstLine: Int): Pair<IntArray, IntArray> {
        val starts = ArrayList<Int>()
        val fills = ArrayList<Int>()
        val lines = layout.lineCount
        var line = firstLine
        while (line < lines) {
            starts += line
            val top = layout.getLineTop(line)
            var end = line + 1
            while (end < lines && contentBottom(end) - top <= pageHeight) end++
            fills += end - 1
            if (end < lines) end = keepTogether(line, end)
            // 标题不落在页底：页尾是标题行就整个挪到下一页（整页都是标题时不挪）
            var keep = end
            while (keep > line + 1 && end < lines && isHeading(keep - 1)) keep--
            line = if (keep > line) keep else end
        }
        if (starts.isEmpty()) {
            starts += 0
            fills += 0
        }
        starts += lines
        return starts.toIntArray() to fills.toIntArray()
    }

    /** 这一页（从第 [line] 行起）本来在第 [end] 行前分页：避开寡行 / 孤行后在哪行前分。 */
    private fun keepTogether(line: Int, end: Int): Int {
        var at = end
        // 寡行：下一页第一行是一段的末行，而这一段从这页（或更前）开始
        if (isParagraphEnd(at)) {
            val first = paragraphFirstLine(at)
            val onPage = at - maxOf(first, line)   // 这一段在这页上有几行
            if (first < at) at = when {
                onPage >= 3 -> at - 1        // 挪一行下去和末行作伴，这页仍留两行以上
                first > line -> first        // 留不够两行：整段挪下去
                else -> at                   // 这页就只有这一段的一两行（大图页）：不动
            }
        }
        // 孤行：这页最后一行是一段的首行，段落还没完
        val last = at - 1
        if (last > line && !isParagraphEnd(last) && paragraphFirstLine(last) == last) at = last
        return at
    }

    /** 第 [line] 行是一段（换行符分开的一段，含 `<br>` 分的行）的最后一行。 */
    private fun isParagraphEnd(line: Int): Boolean {
        val end = layout.getLineEnd(line)
        return line == layout.lineCount - 1 || end >= content.text.length || content.text[end - 1] == '\n'
    }

    private fun paragraphFirstLine(line: Int): Int {
        val start = layout.getLineStart(line)
        val paragraph = content.text.lastIndexOf('\n', start - 1) + 1
        return layout.getLineForOffset(paragraph).coerceAtMost(line)
    }

    private fun isHeading(line: Int): Boolean {
        val at = layout.getLineStart(line)
        return content.text.getSpans(at, at + 1, HeadingSpan::class.java).isNotEmpty()
    }

    fun pageOf(offset: Int): Int {
        val line = layout.getLineForOffset(offset.coerceIn(0, content.text.length))
        var page = pageStarts.binarySearch(line)
        if (page < 0) page = -page - 2
        return firstPage + page.coerceIn(0, (trusted - 1).coerceAtLeast(0))
    }

    fun startOffset(page: Int): Int = layout.getLineStart(pageStarts[local(page)])

    fun pictures(page: Int): Array<PictureSpan> = localPictures(local(page))

    private fun localPictures(p: Int): Array<PictureSpan> {
        val from = layout.getLineStart(pageStarts[p])
        val to = layout.getLineEnd(pageStarts[p + 1] - 1)
        return content.text.getSpans(from, to, PictureSpan::class.java)
    }

    /**
     * 这一页的内容在版心里往下挪多少，才不显得「偏上」：
     * - 整页文字：版心高度不是行高的整数倍，多出来的那不到一行的空白上下均分，而不是全堆在页底；
     * - 只有一张图的页（封面、整页插图）：垂直居中；
     * - 其余（章末的半页、被下一页的大图挤短的页）：照常顶着上沿。
     */
    private fun topInset(p: Int): Int {
        val first = pageStarts[p]
        val last = pageStarts[p + 1] - 1
        if (isPictureOnly(p)) return ((pageHeight - (contentBottom(last) - layout.getLineTop(first))) / 2).coerceAtLeast(0)
        // 按装满时算：避寡行挪掉一行的页，和装满的页上沿对齐
        val fill = pageFills.getOrElse(p) { last }.coerceAtLeast(last)
        val spare = pageHeight - (contentBottom(fill) - layout.getLineTop(first))
        if (spare <= 0) return 0
        val lineHeight = contentBottom(fill) - layout.getLineTop(fill)
        return if (spare <= lineHeight * 3 / 2) spare / 2 else 0
    }

    private fun isPictureOnly(p: Int): Boolean {
        val from = layout.getLineStart(pageStarts[p])
        val to = layout.getLineEnd(pageStarts[p + 1] - 1)
        return localPictures(p).size == 1 && (from until to).all { i ->
            val c = content.text[i]
            c == '\uFFFC' || c == '\u200B' || c.isWhitespace()
        }
    }

    /**
     * @param emboldenEm 加粗：字形描边、每一笔加宽这么多（em）。描边不改字距，分页不受影响，所以画的时候才定、不用重排；
     *   任何字体都有效（系统中文字体多半只有一个字重）。正文里本来就粗的（标题、强调）叠加在上面仍然更粗
     *
     * 两端对齐逐行画（[justification]）：中文字之间的字距画的时候才加（[CjkRun.spacing]），断行、分页不变。
     */
    fun draw(canvas: Canvas, page: Int, emboldenEm: Float = 0f) {
        val p = local(page)
        val first = pageStarts[p]
        val last = pageStarts[p + 1] - 1
        val top = layout.getLineTop(first)
        val bottom = layout.getLineBottom(last)
        // 先量后画：对齐方案是按不加字距的自然宽度算的
        val plans = Array(last - first + 1) { justification(first + it) }
        val paint = layout.paint.apply {
            style = if (emboldenEm > 0f) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
            strokeWidth = emboldenEm * textSize
            strokeJoin = Paint.Join.ROUND   // 笔画尖角处不冒刺
        }
        canvas.save()
        canvas.translate(0f, topInset(p).toFloat())
        canvas.clipRect(0, 0, layout.width, bottom - top)
        canvas.translate(0f, -top.toFloat())
        try {
            for (line in first..last) {
                val plan = plans[line - first]
                CjkRun.spacing = plan?.cjk ?: 0f
                paint.wordSpacing = baseWordSpacing + (plan?.space ?: 0f)
                drawLine(canvas, line, plan?.shift ?: 0f)
            }
        } finally {
            CjkRun.spacing = 0f
            paint.wordSpacing = baseWordSpacing
            paint.style = Paint.Style.FILL
        }
        canvas.restore()
    }

    private val markPaint = Paint()
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = paint.textSize * WAVE_STROKE_EM
    }

    /**
     * 划线 / 选区的底色（版心坐标），要画在字的**下面一层**：和描边加粗的字画进同一个 Canvas 的话，
     * 前面有一个 drawRect，HWUI 画出来的整页字就细一档（真机截图对比过，画笔设置没变），所以由界面单独一层先画。
     */
    fun drawMarks(canvas: Canvas, page: Int, marks: List<Mark>) {
        if (marks.isEmpty()) return
        val p = local(page)
        val first = pageStarts[p]
        val last = pageStarts[p + 1] - 1
        canvas.save()
        canvas.translate(0f, topInset(p) - layout.getLineTop(first).toFloat())
        // 波浪线最后画：查过的词后来又整句划了线，也还看得见
        for (mark in marks.sortedBy { it.wavy }) for (line in first..last) drawMark(canvas, line, mark)
        canvas.restore()
    }

    private val bidiPath = Path()

    /** 一段划线在第 [line] 行上的底色（排版坐标），只涂字形的上下沿（[glyphBox]）。 */
    private fun drawMark(canvas: Canvas, line: Int, mark: Mark) {
        val from = maxOf(mark.start, layout.getLineStart(line))
        val to = minOf(mark.end, layout.getLineVisibleEnd(line))
        if (from >= to) return
        val (glyphTop, glyphBottom) = glyphBox(line)
        if (mark.wavy) return drawWave(canvas, line, from, to, glyphBottom, mark.color)
        markPaint.color = mark.color
        if (hasRtl(line)) {
            // 阿拉伯文 / 希伯来文等：字符偏移和 x 不同向，双向混排时选区还会断成几段。交给 Layout 算可视选区
            // （这种行不另加字距，见 justification，所以和画出来的字对得上）
            bidiPath.reset()
            layout.getSelectionPath(from, to, bidiPath)
            canvas.save()
            canvas.clipRect(0f, glyphTop, layout.width.toFloat(), glyphBottom)
            canvas.drawPath(bidiPath, markPaint)
            canvas.restore()
        } else {
            canvas.drawRect(drawnX(line, from), glyphTop, drawnX(line, to), glyphBottom, markPaint)
        }
    }

    /** 字下的波浪线：中线贴着字形下沿（不超出行底，免得碰到下一行），粗细、起伏都按字号算。 */
    private fun drawWave(canvas: Canvas, line: Int, from: Int, to: Int, glyphBottom: Float, color: Int) {
        val (left, right) = markSpan(line, from, to)
        val em = layout.paint.textSize
        val amplitude = em * WAVE_AMPLITUDE_EM
        val half = em * WAVE_LENGTH_EM / 2
        val y = minOf(glyphBottom, layout.getLineBottom(line) - amplitude - wavePaint.strokeWidth / 2)
        wavePaint.color = color
        bidiPath.reset()
        bidiPath.moveTo(left, y)
        var x = left
        var up = true
        while (x < right) {
            // 控制点的高度是曲线顶点的两倍
            bidiPath.rQuadTo(half / 2, if (up) -amplitude * 2 else amplitude * 2, half, 0f)
            x += half
            up = !up
        }
        canvas.save()
        canvas.clipRect(left, y - em, right, y + em)
        canvas.drawPath(bidiPath, wavePaint)
        canvas.restore()
    }

    /** 一段文字（在第 [line] 行上的那截）画出来的左右沿。 */
    private fun markSpan(line: Int, from: Int, to: Int): Pair<Float, Float> {
        if (!hasRtl(line)) return drawnX(line, from) to drawnX(line, to)
        bidiPath.reset()
        layout.getSelectionPath(from, to, bidiPath)
        val bounds = RectF().also { bidiPath.computeBounds(it, true) }
        return bounds.left to bounds.right
    }

    /** 点 (x, y)（版心坐标）在不在这一页上 [start, end) 那段字上；四周放宽 [slop]，一两个字也点得中。 */
    fun isOn(page: Int, start: Int, end: Int, x: Float, y: Float, slop: Float): Boolean {
        val p = local(page)
        val yy = y - topInset(p) + layout.getLineTop(pageStarts[p])
        return (pageStarts[p] until pageStarts[p + 1]).any { line ->
            val from = maxOf(start, layout.getLineStart(line))
            val to = minOf(end, layout.getLineVisibleEnd(line))
            if (from >= to) return@any false
            val (top, bottom) = glyphBox(line)
            if (yy !in top - slop..bottom + slop) return@any false
            val (left, right) = markSpan(line, from, to)
            x in left - slop..right + slop
        }
    }

    /** 这一行有没有从右往左书写的字（R / AL 类）。 */
    private fun hasRtl(line: Int): Boolean {
        val text = content.text
        for (i in layout.getLineStart(line) until layout.getLineEnd(line)) {
            when (Character.getDirectionality(text[i])) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
            }
        }
        return false
    }

    /**
     * 字形的上下沿（排版坐标）：行顶到基线是字的 ascent，基线往下按画笔的 descent 比例算——
     * 行距加大时 StaticLayout 把多出来的空都加在行底，按整行涂的话上下两行的划线会连成一片。
     */
    private fun glyphBox(line: Int): Pair<Float, Float> {
        val baseline = layout.getLineBaseline(line).toFloat()
        val ascent = -layout.getLineAscent(line).toFloat()
        val fm = layout.paint.fontMetrics
        val descent = ascent * fm.descent / -fm.ascent
        return (baseline - ascent) to minOf(baseline + descent, layout.getLineBottom(line).toFloat())
    }

    /**
     * 一行两端对齐的做法。StaticLayout 不做两端对齐（见 [layout]），全在画的时候由这里做：
     * - 西文行：空白摊到空格上（[space]：在排版词距 [baseWordSpacing] 上加多少）
     * - 有中文字的行（clreq）：空白摊在字与字之间——每个中文字加字距 [cjk]（只加在中文串上，[CjkRun]），每个空格也加这么多；
     *   西文词内不加字距（Bringhurst：不给小写字母加字距）。不这样的话，夹着一两个空格的中英混排行，整行的空白全堆在那一两个空格上
     *
     * [shift]：整行左移多少——行首是中文字时半个字距（字距加在每个字左右各一半），首字贴左沿；行首的中西文间距、开括号的空半格也挪出去。
     * [fills]：画出来顶满版心（不是只挪了行首）。
     */
    private class Justify(val cjk: Float, val space: Float, val shift: Float, val runs: IntArray, val fills: Boolean = true)

    private val plans = arrayOfNulls<Justify>(layout.lineCount)   // 只在主线程碰

    /** 第 [line] 行的对齐方案；不拉伸的行 = null。必须在 [CjkRun.spacing] 为 0 时调用（量的是自然宽度）。 */
    private fun justification(line: Int): Justify? {
        plans[line]?.let { return it.takeIf { it !== NOT_JUSTIFIED } }
        val plan = planJustification(line)
        plans[line] = plan ?: NOT_JUSTIFIED
        return plan
    }

    private fun planJustification(line: Int): Justify? {
        val text = content.text
        val start = layout.getLineStart(line)
        val end = layout.getLineEnd(line)
        if (layout.getParagraphAlignment(line) != Layout.Alignment.ALIGN_NORMAL || hasRtl(line)) return null
        val visibleEnd = layout.getLineVisibleEnd(line)
        if (visibleEnd <= start) return null
        // 行首那个汉字的中西文间距（[HanGap]）朝着行外：不该留，整行左移把它挪出去
        val spaced = text.getSpans(start, start + 1, HanGap::class.java).firstOrNull { text.getSpanStart(it) == start }?.before ?: 0f
        val headGap = spaced + openingTrim(start)
        var spaces = 0
        for (i in start until visibleEnd) if (isWordSpace(text[i])) spaces++
        // 段末行、有图的行不拉：空格还原成本来的宽度（Bringhurst：不对齐的行用正常词距）
        if (end >= text.length || text[end - 1] == '\n' || line == layout.lineCount - 1 ||
            text.getSpans(start, end, PictureSpan::class.java).isNotEmpty()
        ) {
            return if (headGap > 0f || spaces > 0) Justify(0f, -baseWordSpacing, headGap, IntArray(0), fills = false) else null
        }
        // 这一行里按中文排的字（[CjkRun] 的区间，截到行内），记成 [起, 止) 对
        val runs = text.getSpans(start, visibleEnd, CjkRun::class.java)
            .map { maxOf(text.getSpanStart(it), start) to minOf(text.getSpanEnd(it), visibleEnd) }
            .filter { it.first < it.second }
            .sortedBy { it.first }
            .flatMap { listOf(it.first, it.second) }
            .toIntArray()
        var cjk = 0
        for (r in runs.indices step 2) cjk += Character.codePointCount(text, runs[r], runs[r + 1])
        // 自然宽度（含首行缩进、行尾自动断字加的连字符）。getDesiredWidth 自己会把段落的首行缩进加进去，不管这是不是首行：
        // 减掉，换成这一行真正的缩进
        val counted = text.getSpans(start, visibleEnd, LeadingMarginSpan::class.java).sumOf { it.getLeadingMargin(true) }
        var natural = layout.getParagraphLeft(line) + Layout.getDesiredWidth(text, start, visibleEnd, layout.paint) - counted
        // 行尾在两个字母之间断开 = 自动断字，StaticLayout 在行尾画了个连字符（Layout 没有公开问哪行断了字的接口）
        if (end < text.length && isWesternLetter(text[end - 1]) && isWesternLetter(text[end])) {
            natural += layout.paint.measureText("-")
        }
        // 行尾那个汉字的中西文间距同理：空白算进要补的量里
        val last = visibleEnd - Character.charCount(Character.codePointBefore(text, visibleEnd))
        val tailGap = text.getSpans(last, visibleEnd, HanGap::class.java).firstOrNull { text.getSpanStart(it) == last }?.after ?: 0f
        val fill = layout.width - natural + headGap + tailGap
        if (cjk > 0 && fill > 0f && fill <= layout.width * MAX_JUSTIFY) {
            // 字距加在每个字左右各半：首字左边、末字右边那两个半格不算（首字左移贴边、末字贴右沿）
            val head = runs[0] == start
            val tail = runs[runs.size - 1] == visibleEnd
            val gaps = cjk + spaces - (if (head) 0.5f else 0f) - (if (tail) 0.5f else 0f)
            if (gaps >= 1f) {
                val per = fill / gaps
                return Justify(per, per, (if (head) per / 2 else 0f) + headGap, runs)
            }
        }
        // 只拉空格（西文行；差得太多的中文行也只拉空格）。断行不会排出比版心宽的行（长词硬折除外），不压空格
        return when {
            spaces > 0 -> Justify(0f, fill.coerceAtLeast(0f) / spaces, headGap, runs)
            headGap > 0f -> Justify(0f, 0f, headGap, runs, fills = false)
            else -> null
        }
    }

    /** 画笔的 wordSpacing 加在哪些字上（Minikin：空格和不换行空格）。 */
    private fun isWordSpace(c: Char) = c == ' ' || c == '\u00A0'

    /**
     * 行首（不是段首）的全角开括号 / 前引号：字形在右半格，左半格是空的。clreq 的行首挤压：收掉这半格（整行左移）。
     * 只收字形左边真空着的那段、至多半个字：有的中文字体（霞鹜文楷）引号是窄的、贴着左沿，按半格收会把它挪出版心被裁掉
     */
    private fun openingTrim(start: Int): Float {
        val text = content.text
        if (start == 0 || text[start - 1] == '\n' || text[start] !in OPENING) return 0f
        if (text.getSpans(start, start + 1, CjkRun::class.java).isEmpty()) return 0f   // 西文的引号（窄的）不收
        val paint = TextPaint(layout.paint)
        text.getSpans(start, start + 1, MetricAffectingSpan::class.java).forEach { it.updateMeasureState(paint) }
        val bounds = Rect()
        paint.getTextBounds(text, start, start + 1, bounds)
        return bounds.left.toFloat().coerceIn(0f, paint.textSize / 2)
    }

    private fun isWesternLetter(c: Char) = Character.isLetter(c) && !Typography.isCjk(c.code)

    /** [offset]（在第 [line] 行上）画出来比排版位置往右挪了多少：前面的中文字、空格各加的宽度，它自己是中文字的话再加左边那半个字距。 */
    private fun justifyShift(line: Int, offset: Int, plan: Justify): Float {
        val text = content.text
        val start = layout.getLineStart(line)
        var spaces = 0
        for (i in start until offset) if (isWordSpace(text[i])) spaces++
        var cjk = 0
        var inRun = false
        val runs = plan.runs
        for (r in runs.indices step 2) {
            val from = runs[r]
            val to = runs[r + 1]
            if (from >= offset) {
                if (from == offset) inRun = true
                break
            }
            cjk += Character.codePointCount(text, from, minOf(to, offset))
            if (offset < to) inRun = true
        }
        return cjk * plan.cjk + spaces * plan.space + (if (inRun) plan.cjk / 2 else 0f) - plan.shift
    }

    /**
     * 字符位置 [offset] 在第 [line] 行画出来的 x：排版位置 + 两端对齐挪的量（[justifyShift]）。
     * 排版（StaticLayout）不做两端对齐，getPrimaryHorizontal 给的是自然位置。
     * [offset] 正好是这一行末尾（行尾没有空白、被硬折下去的一行）时，getPrimaryHorizontal 会给出下一行行首，要用行宽。
     */
    private fun drawnX(line: Int, offset: Int): Float {
        val plan = justification(line)
        val start = layout.getLineStart(line)
        val at = offset.coerceAtMost(layout.getLineVisibleEnd(line)).coerceAtLeast(start)
        val atLineEnd = offset >= layout.getLineEnd(line) && line != layout.lineCount - 1
        val x = when {
            !atLineEnd -> layout.getPrimaryHorizontal(offset)
            plan != null && plan.fills -> return layout.width.toFloat()
            layout.getParagraphAlignment(line) == Layout.Alignment.ALIGN_NORMAL -> layout.getLineMax(line)   // 含首行缩进
            else -> layout.getLineRight(line)
        }
        return if (plan == null) x else (x + justifyShift(line, at, plan)).coerceAtMost(layout.width.toFloat())
    }

    /**
     * 字符位置在这一页上的位置（版心坐标，含 [topInset]）：选区两端的把手、划线的弹出条用。不在这一页 = null。
     * [end] = 这是一段的结尾：落在行首时算上一行的行尾，而不是下一行的开头。
     */
    fun caretAt(page: Int, offset: Int, end: Boolean): Caret? {
        val p = local(page)
        val line = layout.getLineForOffset(if (end && offset > 0) offset - 1 else offset)
        if (line < pageStarts[p] || line >= pageStarts[p + 1]) return null
        val dy = topInset(p) - layout.getLineTop(pageStarts[p]).toFloat()
        val (glyphTop, glyphBottom) = glyphBox(line)
        val x = drawnX(line, offset)
        return Caret(x, glyphTop + dy, glyphBottom + dy)
    }

    /**
     * 点在 (x, y)（相对这一页的版心左上角）上的字符位置；点在字的右半边算下一个位置（拖选区时手指停在字中间，选到这个字为止）。
     * [clamp] = 点到了正文外面也就近找一行（拖选区时手指出了版心）；否则不在任何一行的文字上 = null。
     */
    fun offsetAt(page: Int, x: Float, y: Float, clamp: Boolean = false): Int? = hit(page, x, y, clamp)?.second

    /** 手指按住的那个字（长按开始选词用）；不在字上 = null。 */
    fun charAt(page: Int, x: Float, y: Float): Int? {
        val (line, offset) = hit(page, x, y, clamp = false) ?: return null
        val start = layout.getLineStart(line)
        val left = x < drawnX(line, offset)
        // 光标 offset 左右两边各是哪个字：从左往右的字在光标右边是 offset、左边是 offset - 1；
        // 从右往左的字（阿拉伯文 / 希伯来文）反过来，offset 那个字在光标左边
        val rtl = offset < layout.getLineEnd(line) && layout.isRtlCharAt(offset)
        val at = when {
            rtl -> if (left) offset else offset - 1
            left -> offset - 1
            else -> offset
        }
        return at.takeIf { it >= start && it < layout.getLineVisibleEnd(line) }
    }

    private fun hit(page: Int, x: Float, y: Float, clamp: Boolean): Pair<Int, Int>? {
        val p = local(page)
        val first = pageStarts[p]
        val last = pageStarts[p + 1] - 1
        var line = layout.getLineForVertical(layout.getLineTop(first) + y.toInt() - topInset(p))
        if (line !in first..last) {
            if (!clamp) return null
            line = line.coerceIn(first, last)
        }
        // 两端对齐的行画出来的字比排版位置往右挪（[justifyShift]），要挪多少取决于落在哪个字上：迭代两三次就稳定
        var xx = x
        val plan = justification(line)
        if (plan != null) {
            var offset = layout.getOffsetForHorizontal(line, x)
            repeat(3) {
                xx = x - justifyShift(line, offset.coerceIn(layout.getLineStart(line), layout.getLineVisibleEnd(line)), plan)
                offset = layout.getOffsetForHorizontal(line, xx)
            }
            xx = x - justifyShift(line, offset.coerceIn(layout.getLineStart(line), layout.getLineVisibleEnd(line)), plan)
        }
        if (!clamp && (xx < layout.getLineLeft(line) || xx > layout.getLineRight(line))) return null
        return line to layout.getOffsetForHorizontal(line, xx)
    }

    /** 这一页正文的字符区间 [start, end)。 */
    fun pageRange(page: Int): IntRange {
        val p = local(page)
        return layout.getLineStart(pageStarts[p]) until layout.getLineEnd(pageStarts[p + 1] - 1)
    }

    /** 只画这一行：Layout 没有公开的按行画的接口，用裁剪让它只画裁剪范围里的那一行（画布已在排版坐标系里）。 */
    /** 只画第 [line] 行，整行左移 [shift]。先裁后移：裁剪框是版心，跟着左移的话行尾那个字会被切掉一截。 */
    private fun drawLine(canvas: Canvas, line: Int, shift: Float) {
        canvas.save()
        canvas.clipRect(0, layout.getLineTop(line), layout.width, layout.getLineBottom(line))
        if (shift != 0f) canvas.translate(-shift, 0f)
        layout.draw(canvas)
        canvas.restore()
    }

    /** 点在 (x, y)（相对这一页的版心左上角）上的链接。 */
    fun linkAt(page: Int, x: Float, y: Float): LinkSpan? {
        val offset = offsetAt(page, x, y) ?: return null
        return (content.text as Spanned).getSpans(offset, offset, LinkSpan::class.java).firstOrNull()
    }

    /** 点在注号上或旁边 [slop] 以内：注号是半个字大的上标，照字形点太难。只认注号，别的链接还是要点中字。 */
    fun footnoteNear(page: Int, x: Float, y: Float, slop: Float): LinkSpan? {
        val text = content.text as Spanned
        val range = pageRange(page)
        return text.getSpans(range.first, range.last + 1, LinkSpan::class.java).firstOrNull {
            val start = text.getSpanStart(it)
            val end = text.getSpanEnd(it)
            Footnotes.isReference(text, start, end) && isOn(page, start, end, x, y, slop)
        }
    }
}
