package dev.zhenlong.reader.reader.text

import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AlignmentSpan
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import kotlin.math.roundToInt

/** 标记：这段是标题（分页时不让标题孤零零落在页底）。 */
class HeadingSpan

/** 标记：这个换行是块（段落、标题…）的结尾，不是 `<br>`。排版时在这里加段距。 */
class ParagraphBreak

/**
 * 标记：这个段末换行底下除了段距，再多留 [lines] 行空白（`<hr>` 的停顿、引用块与正文之间）。
 * 只垫行高、不加字符：划线和进度按字符偏移记，多一个空行都会让它们错位。
 */
class BreathingSpace(val lines: Float)

/** 标记：可点的链接。href 是原文里的相对地址。 */
class LinkSpan(val href: String)

/**
 * 按中文排的一串字（[Typography.cjkRuns]：汉字、中文标点，和中文语境里的引号 / 破折号 / 省略号）。
 * - [face]：系统字体时换成中文字体画。汉字本来就是从这个字体回退来的、字形不变；变的是「“”——……」——
 *   默认字体（Roboto）里它们是窄的西文字形。一整串用同一个字体，相邻标点才能在同一次 shaping 里挤压（`chws`，clreq 的标点挤压）。
 *   自选字体 = null，用它自己的。
 * - 两端对齐的字距：[ChapterLayout] 画某一行时临时设 [spacing]，只加在中文字上，西文词内不加字距。
 *   StaticLayout 断行量宽走 updateMeasureState，不受影响；只有主线程上的 TextLine（画、点按定位）走 updateDrawState。
 */
class CjkRun(face: Typeface?) : MetricAffectingSpan() {
    /** 按 Typeface 的 style（0–3）预先建好，免得每量一段都 create。 */
    private val faces = face?.let { f -> Array(4) { Typeface.create(f, it) } }

    override fun updateMeasureState(tp: TextPaint) = apply(tp)

    override fun updateDrawState(tp: TextPaint) {
        apply(tp)
        if (spacing != 0f) tp.letterSpacing = spacing / tp.textSize
    }

    private fun apply(tp: TextPaint) {
        if (faces != null) tp.typeface = faces[(tp.typeface?.style ?: Typeface.NORMAL) and 3]
    }

    companion object {
        /** 正在画的这一行每个中文字加的字距（px）。只在主线程、画一行的期间不为 0。 */
        @JvmStatic
        var spacing = 0f
    }
}

/**
 * 上标 / 下标：缩到 0.7 倍，基线挪动以**不超出正文这一行的上下沿**为限。
 * 系统的 SuperscriptSpan 按原字号的半个 ascent 上移，缩小后的字顶会高出行顶约 0.2em——
 * 每行是按行裁剪着画的（[ChapterLayout]），出界的那截会在上一行画的时候按上一行的字距再画一遍，成了一串小撇。
 */
class ScriptSpan(private val sup: Boolean) : MetricAffectingSpan() {
    override fun updateMeasureState(tp: TextPaint) = apply(tp)
    override fun updateDrawState(tp: TextPaint) = apply(tp)

    private fun apply(tp: TextPaint) {
        val ascent = -tp.ascent()
        val descent = tp.descent()
        tp.textSize *= SIZE
        tp.baselineShift += if (sup) {
            -minOf(ascent / 2, ascent + tp.ascent()).coerceAtLeast(0f).toInt()
        } else {
            minOf(ascent / 4, descent - tp.descent()).coerceAtLeast(0f).toInt()
        }
    }

    private companion object {
        const val SIZE = 0.7f
    }
}

/**
 * 中西文间距（[Typography.autospace]）：挨着西文字母 / 数字的那个汉字，在西文那一侧多占 [before] / [after] px 空白。
 * 不插字符（划线、进度按字符偏移记），所以是挂在汉字上的 ReplacementSpan：量宽时把空白算进去、画的时候字挪过去。
 * 落在行首 / 行尾的那半格，[ChapterLayout] 的对齐方案会扣掉（clreq：行首行尾不留）。
 */
class HanGap(val before: Float, val after: Float) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        // TextLine 画的时候画笔上可能带着两端对齐的字距（[CjkRun.spacing]），measureText 会算进去
        return (paint.measureText(text, start, end) + before + after).roundToInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        canvas.drawText(text, start, end, x + before, y.toFloat(), paint)
    }
}

/**
 * 一章排版前的内容：带样式的文字 + 锚点位置（目录 / 脚注跳转用）。
 * [cjk]：这一章以中文为主（决定画笔的语言：中文书的西文不断字，西文书按书的语言断字）。
 */
class ChapterText(val text: Spanned, val anchors: Map<String, Int>, val cjk: Boolean = Typography.isCjkText(text))

/**
 * XHTML → 带 span 的文字。只认结构（标题、段落、强调、列表、引用、图片、链接），
 * **不认出版商的 CSS**：换来的是不经 WebView、开书和翻页快一个量级。版式复杂的书可以切到「原版」（Readium）。
 *
 * 段首缩进：中文段两字（clreq）；西文段一个 em，标题后 / 章首第一段齐头不缩（Bringhurst 2.3.1–2.3.2）。
 *
 * @param em 正文一个字的宽度（px），缩进用
 * @param cjkFace 中文串用的字体（见 [CjkRun]）；null = 用正文字体自己的
 * @param image 根据 src 造一个图片 span；返回 null = 这张图取不到，跳过
 */
class ChapterParser(private val em: Int, private val cjkFace: Typeface? = null, private val image: (src: String) -> Any?) {
    /**
     * 走 DOM 时先写进普通的 StringBuilder、span 另记一张表，最后一次性建 [SpannableStringBuilder]。
     * 不直接往 SpannableStringBuilder 里逐字 append：它每改一次字都要把已有的 span 全部过一遍，一章是平方级的
     * （真机《情人》单章 5.7 万字：解析 1.6s）。
     */
    private val out = StringBuilder()
    private val spans = SpanList()
    private val anchors = HashMap<String, Int>()
    private var listDepth = 0
    private var quoteDepth = 0
    /** `<hr>` 所在的换行；引用块前面、后面的换行（见 [breathe]）。 */
    private val breaks = ArrayList<Int>()
    private val quoteStarts = HashSet<Int>()
    private val quoteEnds = HashSet<Int>()
    private var spaceFromNewline = false
    /** 还没有正文段落（章首），或者上一个有字的块是标题：西文段落不缩进。 */
    private var afterHeading = true

    /**
     * 传字节而不是字符串：编码交给 jsoup 从 BOM / XML 声明 / meta 里认。
     * @param title 目录里这一章的标题：章首第一段就是它的话按标题排（见 [promoteTitle]）
     */
    fun parse(xhtml: ByteArray, title: String? = null): ChapterText {
        val body = Jsoup.parse(ByteArrayInputStream(xhtml), null, "").body()
        walk(body)
        trimEnd()
        Typography.cjkRuns(out) { start, end -> spans.add(CjkRun(cjkFace), start, end) }
        autospace()
        breathe()
        val text = spans.applyTo(out)
        if (title != null) promoteTitle(text, title)
        return ChapterText(text, anchors)
    }

    /**
     * calibre 之类工具导出的书常把章标题写成普通段落（`<p class="calibre_4">`），只靠结构认不出来；
     * 章首第一段和目录里的标题一样，就当标题排：不缩进、居中、加粗、放大（同 h2），下面空一行，分页时不落页底。
     */
    private fun promoteTitle(out: SpannableStringBuilder, title: String) {
        val first = out.indexOf('\n').let { if (it < 0) out.length else it }
        if (first == 0 || out.getSpans(0, first, HeadingSpan::class.java).isNotEmpty()) return
        val want = compact(title)
        // 辑名页常拆成两段（「第一辑」「依稀杂忆」）：前两段合起来等于目录标题也算
        val second = out.indexOf('\n', first + 1).let { if (it < 0) out.length else it }
        val end = when (want) {
            compact(out.substring(0, first)) -> first
            compact(out.substring(0, second)) -> second
            else -> return
        }
        out.getSpans(0, end, LeadingMarginSpan::class.java).forEach(out::removeSpan)
        fun span(what: Any) = out.setSpan(what, 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        span(HeadingSpan())
        span(StyleSpan(Typeface.BOLD))
        span(RelativeSizeSpan(HEADING_SIZES[1]))
        span(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER))
        if (end < out.length) {
            // 标题下面已经空了一行，紧跟着的 <hr> / 引用块不再加
            out.getSpans(end, end + 1, BreathingSpace::class.java).forEach(out::removeSpan)
            val gap = "\n$BLANK"
            out.insert(end, gap)
            // anchors 是整数偏移、不随插入移动：标题之后的锚点（脚注、书内目录）要一起往后挪，否则跳转会早两个字、可能落到上一页
            anchors.replaceAll { _, at -> if (at >= end) at + gap.length else at }
            // 标题后的第一段：西文齐头（同 [afterHeading]）
            val next = end + gap.length + 1
            if (next < out.length) {
                val nextEnd = out.indexOf('\n', next).let { if (it < 0) out.length else it }
                if (!Typography.isCjkText(out, next, nextEnd)) {
                    out.getSpans(next, next, LeadingMarginSpan.Standard::class.java)
                        .filter { out.getSpanStart(it) == next && it.getLeadingMargin(false) == 0 }
                        .forEach(out::removeSpan)
                }
            }
        }
    }

    /** 中西文间距（[HanGap]）。上下标（脚注号）贴着字，不加。 */
    private fun autospace() {
        val gap = em * AUTOSPACE_EM
        val scripts = spans.ranges { it is ScriptSpan }
        fun inScript(i: Int) = scripts.any { i in it }
        var at = -1
        var side = 0
        fun flush() {
            if (at < 0) return
            val end = at + Character.charCount(Character.codePointAt(out, at))
            spans.add(HanGap(if (side and 1 != 0) gap else 0f, if (side and 2 != 0) gap else 0f), at, end)
        }
        // 回调按位置从前往后来，同一个字最多前后各一次（先「前」后「后」）
        Typography.autospace(out) { i, before ->
            val western = if (before) i - 1 else i + Character.charCount(Character.codePointAt(out, i))
            if (inScript(western)) return@autospace
            if (i != at) {
                flush()
                at = i
                side = 0
            }
            side = side or if (before) 1 else 2
        }
        flush()
    }

    /**
     * 块与块之间多留的空白（[BreathingSpace]），等全文走完再定，因为要看前后是什么：
     * - `<hr>`：空一行。后面紧跟一行花饰（「—」「* * *」）的，花饰居中、上下各半行
     * - 引用块和正文之间：半行。引用块挨着引用块不加——calibre 有的书把目录每一行都包成一个 `<blockquote>`
     * - 挨着标题的不加：标题上下本来就空着一行
     */
    private fun breathe() {
        val lines = java.util.TreeMap<Int, Float>()
        for (at in quoteStarts) if (at !in quoteEnds) lines[at] = QUOTE_SPACE
        for (at in quoteEnds) if (at !in quoteStarts) lines[at] = QUOTE_SPACE
        for (at in breaks) {
            val next = at + 1
            val end = out.indexOf("\n", next).let { if (it < 0) out.length else it }
            if (next < end && Typography.isOrnament(out.substring(next, end))) {
                spans.add(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), next, end)
                lines[at] = BREAK_SPACE / 2
                lines[end] = BREAK_SPACE / 2
            } else {
                lines[at] = BREAK_SPACE
            }
        }
        for ((at, n) in lines) {
            if (at !in 1 until out.length - 1) continue
            if (out[at - 1] == BLANK[0] || out[at + 1] == BLANK[0]) continue
            spans.add(BreathingSpace(n), at, at + 1)
        }
    }

    private fun compact(s: String) = s.filterNot { it.isWhitespace() || it == '\u3000' || it == '\u200B' }

    private fun walk(parent: Node) {
        for (node in parent.childNodes()) {
            when (node) {
                is TextNode -> text(node.wholeText)
                is Element -> element(node)
            }
        }
    }

    private fun element(e: Element) {
        e.id().takeIf { it.isNotEmpty() }?.let { anchors.putIfAbsent(it, out.length) }
        val tag = e.normalName()
        when (tag) {
            "script", "style", "head", "title", "rt", "rp" -> return
            "br" -> { out.append('\n'); return }
            "hr" -> {
                block()
                if (out.isNotEmpty()) breaks += out.length - 1
                afterHeading = true   // 停顿之后重新起头：西文首段齐头（Bringhurst 2.3.2）
                return
            }
            "img" -> { picture(e.attr("src")); return }
            "image" -> { picture(e.attr("xlink:href").ifEmpty { e.attr("href") }); return }
        }

        val isBlock = tag in BLOCKS
        val isHeading = tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6'
        if (isBlock) block()
        if (isHeading && out.isNotEmpty()) out.append("$BLANK\n")   // 标题上下各空一行
        val start = out.length
        when (tag) {
            "li" -> out.append(if (e.parent()?.normalName() == "ol") "${e.elementSiblingIndex() + 1}. " else "• ")
            "ul", "ol" -> listDepth++
            "blockquote" -> quoteDepth++
        }
        walk(e)
        if (tag == "blockquote") quoteDepth--
        if (tag == "ul" || tag == "ol") listDepth--
        val end = out.length
        if (end > start) style(tag, e, start, end)
        if (isHeading && end > start) out.append("\n$BLANK")
        if (end > start) {
            if (isHeading) afterHeading = true else if (tag in TEXT_BLOCKS) afterHeading = false
        }
        if (isBlock) block()
        if (tag == "blockquote" && end > start) {
            quoteStarts += start - 1
            quoteEnds += out.length - 1
        }
        if (tag == "td" || tag == "th") out.append("  ")
    }

    private fun visibleCount(start: Int, end: Int): Int {
        var n = 0
        var i = start
        while (i < end) {
            val c = Character.codePointAt(out, i)
            if (!Character.isWhitespace(c)) n++
            i += Character.charCount(c)
        }
        return n
    }

    private fun style(tag: String, e: Element, start: Int, end: Int) {
        fun span(what: Any) = spans.add(what, start, end)
        when (tag) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                span(HeadingSpan())
                span(StyleSpan(Typeface.BOLD))
                span(RelativeSizeSpan(HEADING_SIZES[tag[1] - '1']))
                if (tag <= "h2") span(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER))
            }
            // 引用块里不再缩首行：整块已经缩进两字，再缩就叠成四字，诗句、署名这些短行还会参差；段与段靠段距分
            "p" -> if (listDepth == 0 && quoteDepth == 0) {
                when {
                    Typography.isCjkText(out, start, end) -> span(LeadingMarginSpan.Standard(em * 2, 0))   // 中文：首行缩进两字
                    !afterHeading -> span(LeadingMarginSpan.Standard(em, 0))                               // 西文：一个 em
                }
            }
            "blockquote" -> span(LeadingMarginSpan.Standard(em * 2))
            "li" -> span(LeadingMarginSpan.Standard(em * (listDepth - 1).coerceAtLeast(0), em * listDepth))
            "b", "strong" -> span(StyleSpan(Typeface.BOLD))
            "i", "em", "cite" -> span(StyleSpan(Typeface.ITALIC))
            "u" -> span(UnderlineSpan())
            // 几个字以内是脚注号 / 上下标；再长就是出版商拿 <sup> 排的夹注（如「（日本系列电影……）」整段），按小字排在基线上
            "sup", "sub" -> if (visibleCount(start, end) <= SCRIPT_MAX_CHARS) span(ScriptSpan(tag == "sup")) else span(RelativeSizeSpan(NOTE_SIZE))
            "a" -> e.attr("href").takeIf { it.isNotEmpty() }?.let { span(LinkSpan(it)) }
            "center" -> span(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER))
        }
    }

    /** HTML 的空白折叠。源码里两个汉字之间的**换行**不该变成空格（真打的空格要留着）。 */
    private fun text(raw: String) {
        for (c in raw) {
            val atBlockStart = out.isEmpty() || out.last() == '\n'
            when {
                c == '\u3000' && atBlockStart -> {}                      // 段首的全角空格：统一用缩进
                c == ' ' || c == '\n' || c == '\t' || c == '\r' -> {
                    if (!atBlockStart && out.last() != ' ') {
                        out.append(' ')
                        spaceFromNewline = false
                    }
                    if (c == '\n' || c == '\r') spaceFromNewline = true
                }
                else -> {
                    if (spaceFromNewline && out.length >= 2 && out.last() == ' ' && isCjk(c) && isCjk(out[out.length - 2])) {
                        truncate(out.length - 1)
                    }
                    spaceFromNewline = false
                    out.append(c)
                }
            }
        }
    }

    private fun picture(src: String) {
        val span = src.takeIf { it.isNotEmpty() }?.let(image) ?: return
        val start = out.length
        out.append('￼')
        spans.add(span, start, out.length)
    }

    /** 开始 / 结束一个块：保证落在新的一行上，连续的空行并成一个换行。 */
    private fun block() {
        trimEnd()
        if (out.isNotEmpty()) {
            val afterBlank = out.endsWith(BLANK)   // 标题上下撑空行的那一行：本身就是留白，不再加段距
            out.append('\n')
            if (!afterBlank) spans.add(ParagraphBreak(), out.length - 1, out.length)
        }
    }

    private fun trimEnd() {
        var n = out.length
        while (n > 0 && (out[n - 1] == ' ' || out[n - 1] == '\n')) n--
        truncate(n)
    }

    /** 删掉 [n] 之后的字；span 跟着截短，截没了的丢掉（同 SpannableStringBuilder 对 EXCLUSIVE_EXCLUSIVE span 的处理）。 */
    private fun truncate(n: Int) {
        if (n >= out.length) return
        out.setLength(n)
        spans.truncate(n)
    }

    private fun isCjk(c: Char) = c in '⺀'..'鿿' || c in '豈'..'﫿' || c in '＀'..'￯' || c in '　'..'〿'

    private companion object {
        const val BLANK = "\u200B"   // 零宽字符撑起一个空行；纯换行会被 block() 并掉
        val BLOCKS = setOf(
            "p", "div", "section", "article", "aside", "header", "footer", "nav", "main", "figure", "figcaption",
            "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "ul", "ol", "li", "dl", "dt", "dd", "table", "tr", "pre", "center",
        )
        val HEADING_SIZES = floatArrayOf(1.5f, 1.3f, 1.15f, 1.05f, 1f, 1f)
        /** 中西文间距：四分之一个汉字宽（clreq） */
        const val AUTOSPACE_EM = 0.25f
        /** 上下标最多几个字（不算空白），再长按夹注排。 */
        const val SCRIPT_MAX_CHARS = 6
        const val NOTE_SIZE = 0.8f
        /** [BreathingSpace]，单位是行。 */
        const val BREAK_SPACE = 1f
        const val QUOTE_SPACE = 0.5f
        /** 有字的这些块之后，下一个西文段落照常缩进（容器 div / section 不算：标题和正文常各包一层）。 */
        val TEXT_BLOCKS = setOf("p", "blockquote", "li", "pre", "td", "dd", "dt")
    }
}

/**
 * 解析时记下的 span（全是 EXCLUSIVE_EXCLUSIVE，按设置的先后）。
 * 每个 span 设置时都止于当时的文末，之后文字只会在末尾增删，所以按设置顺序排，结尾位置单调不减：
 * 截短时只用从表尾往前看。
 */
private class SpanList {
    private var what = arrayOfNulls<Any>(64)
    private var starts = IntArray(64)
    private var ends = IntArray(64)
    private var size = 0

    fun add(span: Any, start: Int, end: Int) {
        if (size == what.size) {
            what = what.copyOf(size * 2)
            starts = starts.copyOf(size * 2)
            ends = ends.copyOf(size * 2)
        }
        what[size] = span
        starts[size] = start
        ends[size] = end
        size++
    }

    fun truncate(n: Int) {
        var i = size - 1
        var removed = false
        while (i >= 0 && ends[i] > n) {
            ends[i] = n
            if (starts[i] >= n) {
                what[i] = null
                removed = true
            }
            i--
        }
        if (!removed) return
        var w = i + 1
        for (r in i + 1 until size) {
            if (what[r] == null) continue
            what[w] = what[r]
            starts[w] = starts[r]
            ends[w] = ends[r]
            w++
        }
        for (r in w until size) what[r] = null
        size = w
    }

    /** 某类 span 覆盖的区间。 */
    fun ranges(type: (Any) -> Boolean): List<IntRange> = (0 until size).filter { type(what[it]!!) }.map { starts[it] until ends[it] }

    fun applyTo(text: CharSequence): SpannableStringBuilder {
        val out = SpannableStringBuilder(text)
        for (i in 0 until size) out.setSpan(what[i], starts[i], ends[i], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return out
    }
}
