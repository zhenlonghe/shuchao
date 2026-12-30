package dev.zhenlong.reader.reader.text

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.FontFamily
import android.graphics.fonts.SystemFonts
import android.os.Build
import android.os.LocaleList
import android.util.Log
import android.text.SpannedString
import android.text.TextPaint
import android.text.Spanned
import dev.zhenlong.reader.reader.JumpTrail
import dev.zhenlong.reader.reader.PageEstimator
import dev.zhenlong.reader.scan.EpubMetaParser
import dev.zhenlong.reader.scan.InkTone
import dev.zhenlong.reader.scan.ZipReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** 屏幕上的这一页。[bookPage] / [bookPages]：全书页码（估算，见 [PageEstimator]）；[title]：所在章在目录里的标题（页脚用）。 */
class TextPage(val layout: ChapterLayout, val page: Int, val bookPage: Int, val bookPages: Int, val title: String?) {
    val chapter get() = layout.chapter
    val offset get() = layout.startOffset(page)
    val chapterLength get() = layout.content.text.length
}

/**
 * 排版参数；任何一项变了，已排好的章节全部作废。
 * [key]：这组参数的指纹（字体用文件而不是 Typeface 对象），跨进程不变，存进度时一起存（[PageHint]）。
 */
data class TextParams(
    val width: Int,
    val height: Int,
    val textSize: Float,
    val lineHeight: Float,
    val typeface: Typeface,
    val density: Float,
    val key: String,
)

/**
 * 存进度时顺手记下：在 [key] 这组参数下，读到的那一页是本章第 [page] 页（从 0 起）、本章共 [pages] 页。
 * 下次开书参数没变，就只从这一页所在的段排起，不用把这一章前面的部分全排一遍（见 [ChapterLayout] 的 from）。
 */
data class PageHint(val key: String, val page: Int, val pages: Int)

/** 在某一章里落到哪儿。 */
sealed interface Spot {
    /** [hint]：[offset] 是一页的开头，那一页在当时的参数下是第几页（开书恢复进度时才有）。 */
    data class Offset(val offset: Int, val hint: PageHint? = null) : Spot
    data class Progression(val fraction: Double) : Spot
    data class Anchor(val id: String) : Spot
    data object LastPage : Spot
}

/**
 * 原生文字引擎：XHTML → [ChapterParser] → StaticLayout 分页 → 直接画在 Canvas 上，不经 WebView。
 * 一个循环始终朝最新的目标干活（同 [dev.zhenlong.reader.reader.ReaderHostViewModel] 的漫画翻页）；
 * 章内翻页是同步的（换个页号重画），跨章才需要排版，所以相邻章节提前排好。
 */
class TextEngine(
    private val scope: CoroutineScope,
    private val zip: ZipReader,
    private val documents: List<String>,
    /** 每个章节文档在目录里的标题；没有自己条目的（一章拆成多个文件）= null */
    private val titles: List<String?>,
    private val estimator: PageEstimator,
    startChapter: Int,
    startSpot: Spot,
    /** OPF 的 dc:language（见 [dev.zhenlong.reader.scan.EpubSpine.language]） */
    bookLanguage: String? = null,
) {
    // 画笔的语言：中文章节 = 中文（简 / 繁）在前；西文章节 = 书的语言在前（StaticLayout 按第一个语言断字）
    private val cjkLocale = Typography.cjkLanguage(bookLanguage, Locale.getDefault())
    private val latinLocale = Typography.latinLanguage(bookLanguage)
    private val cjkLocales = LocaleList(cjkLocale, latinLocale)
    private val latinLocales = LocaleList(latinLocale, cjkLocale)

    /** 页脚写的章名：没有自己条目的文档沿用前一个有条目的 */
    private val footerTitles: List<String?> = documents.indices.map { i -> (i downTo 0).firstNotNullOfOrNull { titles.getOrNull(it) } }
    private val _page = MutableStateFlow<TextPage?>(null)
    val page: StateFlow<TextPage?> = _page

    private var params: TextParams? = null
    private var target: Pair<Int, Spot>? = startChapter.coerceIn(0, documents.size - 1) to startSpot
    private val layouts = HashMap<Int, ChapterLayout>()   // 只在主线程碰
    private var loader: Job? = null
    private val trail = JumpTrail<Pair<Int, Int>>()       // 跳走前的（章，字），返回键回去
    private var jumpFrom: Pair<Int, Int>? = null          // 正在跳：到了之后确实换了地方才记进 trail

    fun setParams(p: TextParams) {
        if (p == params || p.width <= 0 || p.height <= 0) return
        params = p
        layouts.clear()
        estimator.reset()
        // 保持读到的那个字不动，而不是保持页号
        _page.value?.let { target = it.chapter to Spot.Offset(it.offset) }
        load()
    }

    /** @return false = 已经是全书最后一页，往后没有了 */
    fun turn(forward: Boolean): Boolean {
        val now = _page.value ?: return true
        trail.turned()
        var layout = now.layout
        var page = now.page
        // 开书时只排了一截的章，整章排好了就换过去（分页相同，页号不变）
        if (!layout.complete) layouts[now.chapter]?.takeIf { it.complete }?.let { layout = it; page = it.pageOf(now.offset) }
        val next = page + if (forward) 1 else -1
        when {
            next in layout.pages && picturesReady(layout, next) -> show(layout, next)
            next in layout.pages -> go(now.chapter, Spot.Offset(layout.startOffset(next)))
            !layout.complete && forward -> go(now.chapter, Spot.Offset(layout.coveredEnd))
            !layout.complete && next >= 0 -> go(now.chapter, Spot.Offset(layout.startOffset(layout.pages.first) - 1))
            forward && now.chapter + 1 < documents.size -> go(now.chapter + 1, Spot.Offset(0))
            !forward && now.chapter > 0 -> go(now.chapter - 1, Spot.LastPage)
            else -> return !forward
        }
        return true
    }

    /** 跳到别处（目录、进度条、划线、链接）：记住来处，返回键回去。 */
    fun jump(chapter: Int, spot: Spot) {
        if (chapter !in documents.indices) return
        if (jumpFrom == null) jumpFrom = _page.value?.let { it.chapter to it.offset }
        go(chapter, spot)
    }

    /** 换了阅读模式：之前的来处不算数了。 */
    fun forgetJumps() {
        jumpFrom = null
        trail.clear()
    }

    fun go(chapter: Int, spot: Spot) {
        if (chapter !in documents.indices) return
        target = chapter to spot
        load()
    }

    /** 跳到全书第 [bookPage] 页（目录页的进度条）。排好的章按真实分页跳，没排过的按章内字数比例。 */
    fun seek(bookPage: Int) {
        val s = estimator.seek(bookPage) ?: return
        val layout = layouts[s.chapter]?.takeIf { it.complete && s.page in it.pages }
        jump(s.chapter, layout?.let { Spot.Offset(it.startOffset(s.page)) } ?: Spot.Progression(s.fraction))
    }

    /** 点了正文里的链接。书内的就跳过去（记住来处），书外的不理。@return 是否处理了 */
    fun follow(link: LinkSpan): Boolean {
        val now = _page.value ?: return false
        if (isExternal(link)) return true
        val chapter = documents.indexOf(documentOf(link, now.chapter))
        if (chapter < 0) return true
        jump(chapter, link.href.substringAfter('#', "").takeIf { it.isNotEmpty() }?.let { Spot.Anchor(it) } ?: Spot.Offset(0))
        return true
    }

    private fun isExternal(link: LinkSpan) = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(link.href)

    /** 链接指向的文档（ZIP 条目名）；只有 #片段 = 本章。 */
    private fun documentOf(link: LinkSpan, chapter: Int): String {
        val path = link.href.substringBefore('#')
        return if (path.isEmpty()) documents[chapter] else EpubMetaParser.resolve(documents[chapter], path)
    }

    /** 点的是注号（[Footnotes.isReference]）时那条注释的文字；不是注号 / 取不到 = null，当普通链接跳。注释所在的文档不必在阅读顺序里。 */
    suspend fun footnote(layout: ChapterLayout, link: LinkSpan): String? {
        val text = layout.content.text as Spanned
        val id = link.href.substringAfter('#', "")
        if (id.isEmpty() || isExternal(link) || !Footnotes.isReference(text, text.getSpanStart(link), text.getSpanEnd(link))) return null
        return withContext(Dispatchers.Default) {
            runCatching {
                Footnotes.extract(zip.readBytes(zip.entries.getValue(documentOf(link, layout.chapter)), MAX_XHTML_BYTES), id)
            }.getOrNull()
        }
    }

    /** @return 是否有「来处」可回 */
    fun back(): Boolean {
        val (chapter, offset) = trail.back() ?: return false
        go(chapter, Spot.Offset(offset))
        return true
    }

    fun chapterOf(documentPath: String): Int? = documents.indexOf(documentPath).takeIf { it >= 0 }

    fun documentOf(chapter: Int): String = documents[chapter]

    /** 章名（目录标题；没有自己条目的文档沿用前一个）：划线列表用。 */
    fun titleOf(chapter: Int): String? = footerTitles.getOrNull(chapter)

    /**
     * 目录页写的起始页码（全书，从 1 起）：[anchor] = null 是章首。章内的锚点只有排好了版的章才知道在第几页，不知道 = null。
     * 和页脚同一套估算（[PageEstimator]）。
     */
    fun startPage(chapter: Int, anchor: String?): Int? {
        val page = if (anchor == null) 0 else {
            val layout = layouts[chapter]?.takeIf { it.complete } ?: return null
            layout.pageOf(layout.content.anchors[anchor] ?: return null)
        }
        return estimator.locate(chapter, page + 1)?.first
    }

    /**
     * 章内第 [offset] 个字在全书第几页（估算，全书进度条上标划线用）。没排过的章不知道总字数，
     * 按已经排好的章「每字节多少字」折算：同一本书各章的标记疏密差不多，错也只错在这一章之内。
     */
    fun bookPageOf(chapter: Int, offset: Int): Int? {
        layouts[chapter]?.takeIf { it.complete }?.let { return estimator.locate(chapter, it.pageOf(offset) + 1)?.first }
        fun bytes(c: Int) = zip.entries[documents[c]]?.size ?: 0L
        val length = layouts[chapter]?.content?.text?.length?.toDouble() ?: run {
            val chars = layouts.values.sumOf { it.content.text.length.toLong() }
            val known = layouts.keys.sumOf(::bytes)
            if (known > 0) bytes(chapter) * chars.toDouble() / known else 0.0
        }
        return estimator.pageAt(chapter, if (length > 0) offset / length else 0.0)
    }

    private fun load() {
        if (loader?.isActive == true) return
        loader = scope.launch {
            while (true) {
                val p = params ?: return@launch
                val (chapter, spot) = target ?: break
                val have = layouts[chapter]
                val layout = when {
                    have == null -> build(chapter, p, spot)
                    have.covers(offsetOf(have.content, spot)) -> have
                    else -> complete(have, p)
                } ?: run { target = null; jumpFrom = null; return@launch }
                if (p != params) continue
                val page = if (spot == Spot.LastPage) layout.pages.last else layout.pageOf(offsetOf(layout.content, spot))
                decodePictures(layout, page)
                if (target != chapter to spot) continue
                target = null
                show(layout, page)
                jumpFrom?.let { from -> if (from.first != chapter || from.second !in layout.pageRange(page)) trail.leave(from) }
                jumpFrom = null

                // 备好下一步：前后页的图、这一章没排完的部分、下一章的版
                decodePictures(layout, page + 1)
                decodePictures(layout, page - 1)
                if (!layout.complete && p == params && layouts[chapter] === layout) complete(layout, p)
                if (target == null && p == params && chapter + 1 < documents.size && chapter + 1 !in layouts) build(chapter + 1, p)
                if (target == null) break
            }
            _page.value?.chapter?.let { c -> layouts.keys.retainAll { it in c - 1..c + 1 } }
        }
    }

    private fun offsetOf(content: ChapterText, spot: Spot): Int = when (spot) {
        is Spot.Offset -> spot.offset
        is Spot.Progression -> (spot.fraction * content.text.length).toInt()
        is Spot.Anchor -> content.anchors[spot.id] ?: 0
        Spot.LastPage -> Int.MAX_VALUE
    }

    private fun show(layout: ChapterLayout, page: Int) {
        estimator.record(layout.chapter, layout.estimatedPageCount)
        val (bookPage, bookPages) = estimator.locate(layout.chapter, page + 1) ?: (page + 1 to layout.estimatedPageCount)
        _page.value = TextPage(layout, page, bookPage, bookPages, footerTitles.getOrNull(layout.chapter))
        // 章内翻页走的是同步路径，这里顺手把再下一页的图也备上，并放掉走远了的
        scope.launch {
            decodePictures(layout, page + 1)
            decodePictures(layout, page - 1)
            for (far in listOf(page - 2, page + 2)) if (far in layout.pages) layout.pictures(far).forEach { it.bitmap = null }
        }
    }

    /** 存进度时一起存的页号提示；整章页数还不知道就不存。 */
    fun hintOf(page: TextPage): PageHint? {
        val key = params?.key ?: return null
        val pages = page.layout.knownPageCount ?: layouts[page.chapter]?.takeIf { it.complete }?.knownPageCount ?: return null
        return PageHint(key, page.page, pages)
    }

    private fun picturesReady(layout: ChapterLayout, page: Int) = layout.pictures(page).all { it.bitmap != null }

    private suspend fun decodePictures(layout: ChapterLayout, page: Int) {
        if (page !in layout.pages) return
        val missing = layout.pictures(page).filter { it.bitmap == null }
        if (missing.isEmpty()) return
        withContext(Dispatchers.Default) {
            for (span in missing) runCatching {
                val bytes = zip.readBytes(zip.entries.getValue(span.entry), MAX_IMAGE_BYTES)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= span.width && bounds.outHeight / (sample * 2) >= span.height) sample *= 2
                span.bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample; inMutable = true })
                    ?.let(InkTone::apply)
            }
        }
    }

    // 每章一支自己的画笔：排版在后台线程，主线程同时可能在用别的章的画笔画（画的时候会改描边、字距）。
    // LINEAR_TEXT + SUBPIXEL：字的步进、字距都用小数。不开的话 Minikin 把步进和字距都取整到像素（字号 39px 的汉字步进 38px；
    // 两端对齐每字 1.6px 的字距变成 2px，二十个字多出 8px，夹在中间的空格被挤没）
    private fun paintFor(p: TextParams, cjk: Boolean = true) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.BLACK
        textSize = p.textSize
        typeface = p.typeface
        textLocales = if (cjk) cjkLocales else latinLocales
    }

    @Volatile
    private var cjkFace: Pair<Typeface, Typeface?>? = null

    /**
     * 中文串用的字体（[CjkRun]）：正文字体画不出全角的「“”——……」时（系统字体 = Roboto 在前），
     * 取系统给汉字回退到的那个字体（按画笔的语言选简繁），让整串中文都由它画。汉字字形和原来一样。
     * 正文字体自己的引号就是全角的（中文字体）= null。
     */
    private fun cjkFaceFor(p: TextParams): Typeface? {
        cjkFace?.let { (base, face) -> if (base == p.typeface) return face }
        val face = runCatching { findCjkFace(paintFor(p)) }.getOrNull()
        cjkFace = p.typeface to face
        return face
    }

    private fun findCjkFace(paint: TextPaint): Typeface? {
        val em = paint.textSize
        if (paint.measureText("\u201C") >= em * 0.9f) return null   // 正文字体自己有全角引号
        // 用户选的中文字体自己有汉字（如霞鹜文楷：引号是窄的西文形）= 用它自己的，不能整串换成系统中文字体，否则选了等于没选
        if (paint.typeface != Typeface.DEFAULT && ownsHan(paint)) return null
        // 系统给这种文字配的中文字体：fonts.xml 里按语言分的字面（同一个 ttc 里简 / 繁 / 日 / 韩各一个），和汉字回退时用的是同一个。
        // 不用 TextRunShaper.getFont 问：真机上它给的字面号不对（简体是 #2，它说 #0 = 日文）
        val script = when (cjkLocale.language) {
            "ja" -> "Jpan"
            "ko" -> "Kore"
            else -> cjkLocale.script.ifEmpty { "Hans" }
        }
        val font = SystemFonts.getAvailableFonts()
            .filter { f -> f.style.weight == 400 && f.style.slant == 0 && (0 until f.localeList.size()).any { f.localeList[it].script == script } }
            .minByOrNull { if (it.file?.name?.contains("Sans") == true) 0 else 1 }
            ?: return null
        val face = Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build())
            .setSystemFallback("sans-serif")
            .build()
        // 这个字体里的引号也得是全角的，不然换了也白换
        val probe = TextPaint(paint).apply { typeface = face }
        val full = probe.measureText("\u201C") >= em * 0.9f
        Log.i(TAG, "cjk face: ${font.file?.name} #${font.ttcIndex} $script full-width quotes=$full")
        return face.takeIf { full }
    }

    /** 汉字是不是由画笔的字体本身（而不是系统回退）画的：从文件描述符载入的用户字体 [android.graphics.fonts.Font.getFile] 是 null。 */
    private fun ownsHan(paint: TextPaint): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val glyphs = android.graphics.text.TextRunShaper.shapeTextRun("永", 0, 1, 0, 1, 0f, 0f, false, paint)
        return glyphs.glyphCount() > 0 && glyphs.getFont(0).file == null
    }

    /**
     * 解析 + 排版一章。章很长、要去的地方后面还有很多字时（开书、跳目录），先只排到那一页之后几页就交出去，
     * 整章在显示之后接着排（[complete]）。续读时有页号提示（[PageHint]）就从读到的那一页所在的段排起。
     * 真机《情人》一章 5.7 万字、读到第 73 页：整章排版 ≈ 0.4s → 只排 5 页 ≈ 0.07s。
     */
    private suspend fun build(chapter: Int, p: TextParams, spot: Spot = Spot.LastPage): ChapterLayout? = withContext(Dispatchers.Default) {
        var paint = paintFor(p)
        runCatching {
            val document = documents[chapter]
            val parser = ChapterParser(em = p.textSize.toInt(), cjkFace = cjkFaceFor(p)) { src ->
                val entry = EpubMetaParser.resolve(document, src)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                zip.entries[entry]?.let { e -> zip.open(e).use { BitmapFactory.decodeStream(it, null, bounds) } }
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    PictureSpan(entry, bounds.outWidth, bounds.outHeight, p.width, p.height, p.textSize, p.density)
                } else null
            }
            val content = parser.parse(zip.readBytes(zip.entries.getValue(document), MAX_XHTML_BYTES), titles.getOrNull(chapter))
            paint = paintFor(p, content.cjk)
            val target = offsetOf(content, spot)
            val partial = partialEnd(content, target, p)?.let { upTo ->
                val hint = (spot as? Spot.Offset)?.hint?.takeIf { it.key == p.key && it.page in 0 until it.pages && target in 1 until content.text.length }
                if (hint != null) {
                    // 上次读到的那一页：从它所在的段排起
                    val from = content.text.lastIndexOf('\n', target - 1) + 1
                    ChapterLayout(chapter, content, paint, p.width, p.height, p.lineHeight, upTo, from, target, hint.page, hint.pages)
                        .takeIf { it.covers(target) }
                } else null
                    ?: ChapterLayout(chapter, content, paint, p.width, p.height, p.lineHeight, upTo).takeIf { it.covers(target) }
            }
            partial ?: ChapterLayout(chapter, content, paint, p.width, p.height, p.lineHeight)
        }.getOrElse {
            // 坏掉的一章不能把整本书卡住
            ChapterLayout(chapter, ChapterText(SpannedString("（这一章无法显示）"), emptyMap()), paint, p.width, p.height, p.lineHeight)
        }
    }.also { if (it != null && p == params) layouts[chapter] = it }

    /**
     * 只排前半截的话排到哪（段首）；不值得（章不长、要去的地方离章末不远）= null。
     * 多排 [PARTIAL_PAGES] 页的量：末尾两页不算数，剩下的够翻几页，整章一般已经在后台排好了。
     */
    private fun partialEnd(content: ChapterText, target: Int, p: TextParams): Int? {
        val text = content.text
        if (target >= text.length) return null
        // 一页大约多少字：汉字一个字一个字宽，西文一个字母约半个字宽
        val sample = text.subSequence(target, minOf(text.length, target + 400))
        val cjk = sample.count { it in '\u2E80'..'\u9FFF' || it in '\uF900'..'\uFFEF' } > sample.length / 2
        val perLine = (if (cjk) 1 else 2) * p.width / p.textSize
        val lines = p.height / (p.textSize * p.lineHeight)
        val margin = (PARTIAL_PAGES * perLine * lines).toInt()
        val newline = text.indexOf('\n', target + margin)
        if (newline < 0) return null
        val upTo = newline + 1
        return upTo.takeIf { text.length - upTo >= margin }
    }

    /** 把只排了前半截的章整章排完。 */
    private suspend fun complete(partial: ChapterLayout, p: TextParams): ChapterLayout {
        val full = withContext(Dispatchers.Default) {
            ChapterLayout(partial.chapter, partial.content, paintFor(p, partial.content.cjk), p.width, p.height, p.lineHeight)
        }
        if (p == params) layouts[partial.chapter] = full
        return full
    }

    private companion object {
        const val TAG = "Reader"
        const val MAX_XHTML_BYTES = 16L * 1024 * 1024
        const val MAX_IMAGE_BYTES = 64L * 1024 * 1024
        const val PARTIAL_PAGES = 5
    }
}
