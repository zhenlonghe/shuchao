package dev.zhenlong.reader.reader

import android.app.Application
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.zhenlong.reader.ReaderApp
import dev.zhenlong.reader.data.Book
import dev.zhenlong.reader.data.BookKind
import dev.zhenlong.reader.data.Highlight
import dev.zhenlong.reader.data.ReaderStyle
import dev.zhenlong.reader.reader.text.PageHint
import dev.zhenlong.reader.reader.text.Spot
import dev.zhenlong.reader.reader.text.TextEngine
import dev.zhenlong.reader.reader.text.TextParams
import dev.zhenlong.reader.scan.EpubMetaParser
import dev.zhenlong.reader.scan.TocItem
import dev.zhenlong.reader.scan.ZipReader
import dev.zhenlong.reader.scan.openZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.shared.util.Url

/** 导航参数：这本是从上一卷的最后一页接着翻过来的。 */
const val ARG_NEXT_VOLUME = "next"

sealed interface HostState {
    data object Loading : HostState
    data object Failed : HostState
    class Ready(val book: Book, val manga: MangaSession, val text: TextEngine, val toc: List<TocItem>) : HostState
}

/**
 * 阅读页的入口：开 ZIP、读阅读顺序、判定文字 / 漫画，决定用哪个渲染器——
 * 漫画直接解码图片（本类负责翻页、预加载）；文字书用原生排版引擎 [TextEngine]；
 * 「原版」模式才交给 Readium（[ReaderViewModel]，用到时才创建）。进度都由本类落库。
 */
class ReaderHostViewModel(app: Application, savedState: SavedStateHandle) : AndroidViewModel(app) {
    private val reader = app as ReaderApp
    private val dao = reader.db.dao()
    val bookId: String = checkNotNull(savedState["bookId"])
    private val nextVolume = savedState[ARG_NEXT_VOLUME] ?: false
    private val createdAt = SystemClock.uptimeMillis()

    private val _state = MutableStateFlow<HostState>(HostState.Loading)
    val state: StateFlow<HostState> = _state

    /** 打开时自动判定，用户可在工具条里改，改了按书记住。两种模式各用各的一套偏好。 */
    private val _mode = MutableStateFlow(BookKind.TEXT)
    val mode: StateFlow<BookKind> = _mode

    val mangaStyle: StateFlow<ReaderStyle> = reader.settings.filterNotNull().map { it.mangaStyle }
        .stateIn(viewModelScope, SharingStarted.Eagerly, reader.settings.value?.mangaStyle ?: ReaderStyle.MANGA_DEFAULT)

    val textStyle: StateFlow<ReaderStyle> = reader.settings.filterNotNull().map { it.readerStyle }
        .stateIn(viewModelScope, SharingStarted.Eagerly, reader.settings.value?.readerStyle ?: ReaderStyle())

    private val _fonts = MutableStateFlow<List<UserFont>>(emptyList())
    val fonts: StateFlow<List<UserFont>> = _fonts
    private val typefaces = HashMap<String, Typeface>()

    /** 中文书用 [ReaderStyle.cjkFont]，西文书用 [ReaderStyle.latinFont]；开书时定。 */
    var cjkBook = true
        private set

    private var zip: ZipReader? = null

    init {
        viewModelScope.launch {
            _state.value = withContext(Dispatchers.IO) { open() }
            val ready = _state.value as? HostState.Ready ?: return@launch
            applyTextParams()
            // 排版偏好 / 字体列表变了 → 重排，读到的那个字留在原地
            launch { textStyle.collect { applyTextParams() } }
            launch { fonts.collect { applyTextParams() } }
            launch {
                ready.text.page.collect { page ->
                    if (page != null && _mode.value == BookKind.TEXT) {
                        logFirstPage("text")
                        scheduleSave()
                    }
                }
            }
        }
    }

    private fun logFirstPage(engine: String) {
        if (firstPageLogged) return
        firstPageLogged = true
        Log.i(TAG, "first page in ${SystemClock.uptimeMillis() - createdAt}ms ($engine)")
    }

    private suspend fun open(): HostState {
        val book = dao.book(bookId) ?: return HostState.Failed
        return try {
            val zip = openZip(reader, Uri.parse(book.fileUri)).also { this.zip = it }
            val (spine, toc) = EpubMetaParser.parseStructure(zip)?.takeIf { it.first.documents.isNotEmpty() } ?: error("no spine")
            val manga = MangaSession(zip, spine.documents)

            val detected = when {
                book.lastOpenedAt != null -> book.kind   // 打开过 = 判定过，不用再抽样读十几个章节
                spine.fixedLayout -> BookKind.MANGA
                MangaDetector.isManga(MangaDetector.sampleIndices(manga.pageCount).mapNotNull { runCatching { manga.sample(it) }.getOrNull() }) ->
                    BookKind.MANGA
                else -> BookKind.TEXT
            }
            if (detected != book.kind) dao.saveKind(bookId, detected)
            _mode.value = book.kindOverride ?: detected

            // 从上一卷接着翻过来的：这一卷早就读完了就从头开始，不然一进来又是最后一页；读到一半的照常续读
            val restart = nextVolume && (book.progress ?: 0f) >= FINISHED
            target = if (restart) 0 else (book.pageIndex ?: chapterOf(book.locatorJson, manga) ?: 0).coerceIn(0, manga.pageCount - 1)

            cjkBook = isCjkBook(spine.language, book.title)
            _fonts.value = reader.settings.filterNotNull().first().fontsFolderUri?.let { listUserFonts(reader, Uri.parse(it)) }.orEmpty()
            val estimator = PageEstimator(spine.documents.map { zip.entries[it]?.size ?: 0L })
            // 目录里每个文档的第一条标题：章首当标题排、页眉写章名
            val titles = spine.documents.map { doc -> toc.firstOrNull { it.document == doc }?.title }
            val text = TextEngine(viewModelScope, zip, spine.documents, titles, estimator, target, if (restart) Spot.Offset(0) else startSpot(book.locatorJson), spine.language)
            HostState.Ready(book, manga, text, toc)
        } catch (e: Exception) {
            Log.w(TAG, "cannot open ${book.fileName}", e)
            HostState.Failed
        }
    }

    /** Readium 存的位置 → 第几个章节文档。 */
    private fun chapterOf(locatorJson: String?, manga: MangaSession): Int? = runCatching {
        val href = JSONObject(locatorJson!!).getString("href")
        manga.indexOf(Url(href)?.path ?: href)
    }.getOrNull()

    /** 库里存的位置落在章内哪儿：原生引擎存的有精确的字符偏移，Readium 存的只有章内进度。 */
    private fun startSpot(locatorJson: String?): Spot = runCatching {
        val locations = JSONObject(locatorJson!!).getJSONObject("locations")
        if (!locations.has("charOffset")) return@runCatching Spot.Progression(locations.optDouble("progression", 0.0))
        val hint = locations.optJSONObject("page")?.let { PageHint(it.getString("layout"), it.getInt("index"), it.getInt("count")) }
        Spot.Offset(locations.getInt("charOffset"), hint)
    }.getOrDefault(Spot.Offset(0))

    /** 切换模式，从同一处接着读。[chapterHint] / [progressionHint]：从「原版」（Readium）切出来时它读到的位置。 */
    fun setMode(kind: BookKind, chapterHint: String? = null, progressionHint: Double? = null) {
        val from = _mode.value
        if (kind == from) return
        viewModelScope.launch {
            val ready = _state.value as? HostState.Ready ?: return@launch
            // 这一刻读到第几章、章内多少
            val chapter = when (from) {
                BookKind.MANGA -> _page.value?.index
                BookKind.TEXT -> ready.text.page.value?.chapter
                BookKind.WEB -> chapterHint?.let(ready.manga::indexOf)
            }
            val fraction = when (from) {
                BookKind.TEXT -> ready.text.page.value?.let { it.offset.toDouble() / it.chapterLength.coerceAtLeast(1) }
                BookKind.WEB -> progressionHint
                BookKind.MANGA -> null
            } ?: 0.0
            if (from != BookKind.WEB) saveNow()   // 「原版」一创建就读库里的位置，先落库再切；它自己的进度它自己存
            trail.clear()
            ready.text.forgetJumps()
            if (chapter != null) {
                target = chapter
                _page.value = null
                ready.text.go(chapter, Spot.Progression(fraction))
            }
            dao.saveKindOverride(bookId, kind)
            _mode.value = kind
            if (kind == BookKind.MANGA) load()
        }
    }

    // ---- 文字（原生引擎）--------------------------------------------------------------------------

    private var textViewport: Triple<Int, Int, Float>? = null
    private var spToPx = 1f

    /** 界面量出版心的像素尺寸后调用。 */
    fun setTextViewport(width: Int, height: Int, density: Float, spToPx: Float) {
        textViewport = Triple(width, height, density)
        this.spToPx = spToPx
        applyTextParams()
    }

    private fun applyTextParams() {
        val (w, h, density) = textViewport ?: return
        val engine = (_state.value as? HostState.Ready)?.text ?: return
        val style = textStyle.value
        val textSize = BASE_TEXT_SP * spToPx * style.fontScaleFor(cjkBook).toFloat()
        val lineHeight = style.lineHeight.toFloat()
        // 跨进程不变的指纹：字体用文件 URI；系统升级可能换字体 / 断行规则，带上系统版本；排版代码改了就改 LAYOUT_VERSION
        val font = userFont(style)?.uri?.toString() ?: "system"
        val key = listOf(LAYOUT_VERSION, Build.VERSION.INCREMENTAL, w, h, textSize, lineHeight, density, font).joinToString("|")
        engine.setParams(TextParams(w, h, textSize, lineHeight, typefaceOf(style), density, key))
    }

    /** 这本书该用的用户字体；没选 / 文件不在了（被删 / 授权被撤）= null，用系统字体。 */
    private fun userFont(style: ReaderStyle) = style.fontFor(cjkBook)?.let { name -> _fonts.value.firstOrNull { it.fileName == name } }

    // 直接映射字体文件：20MB 的字体也是瞬间的事
    private fun typefaceOf(style: ReaderStyle): Typeface = userFont(style)?.let { font ->
        typefaces.getOrPut(font.uri.toString()) {   // 键用 URI：换了字体文件夹后同名字体不串
            runCatching {
                reader.contentResolver.openFileDescriptor(font.uri, "r")!!.use { Typeface.Builder(it.fileDescriptor).build() }
            }.getOrDefault(Typeface.DEFAULT)
        }
    } ?: Typeface.DEFAULT

    fun setTextStyle(style: ReaderStyle) {
        viewModelScope.launch { reader.prefs.setReaderStyle(BookKind.TEXT, style) }
    }

    /** 用户在字体面板里选了字体文件夹（SAF 授权，一次即可）。 */
    fun setFontsFolder(uri: Uri) {
        val resolver = reader.contentResolver
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        reader.settings.value?.fontsFolderUri?.let(Uri::parse)?.takeIf { it != uri }?.let {
            runCatching { resolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        viewModelScope.launch {
            reader.prefs.setFontsFolderUri(uri.toString())
            _fonts.value = withContext(Dispatchers.IO) { listUserFonts(reader, uri) }
        }
    }

    /** 打开字体面板时重读字体文件夹：新放进去的字体不用重开书就能选。没变就不动（不触发重排）。 */
    fun refreshFonts() {
        val folder = reader.settings.value?.fontsFolderUri ?: return
        viewModelScope.launch {
            val fresh = withContext(Dispatchers.IO) { listUserFonts(reader, Uri.parse(folder)) }
            if (!sameFonts(fresh, _fonts.value)) _fonts.value = fresh
        }
    }

    // ---- 划线（只有原生文字模式）----------------------------------------------------------------------

    val highlights: StateFlow<List<Highlight>> = dao.observeHighlights(bookId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 把第 [chapter] 章的 [start, end) 划上第 [color] 种颜色。 */
    fun addHighlight(chapter: Int, start: Int, end: Int, color: Int, text: CharSequence) {
        val engine = (_state.value as? HostState.Ready)?.text ?: return
        if (start >= end) return
        val excerpt = text.subSequence(start, end).toString().replace("\uFFFC", "").trim()
        val highlight = Highlight(
            bookId = bookId,
            document = engine.documentOf(chapter),
            startOffset = start,
            endOffset = end,
            color = color,
            text = excerpt,
            createdAt = System.currentTimeMillis(),
            chapterTitle = engine.titleOf(chapter),
        )
        reader.launch { dao.insertHighlight(highlight) }
    }

    fun recolorHighlight(highlight: Highlight, color: Int) {
        reader.launch { dao.recolorHighlight(highlight.id, color) }
    }

    fun deleteHighlight(highlight: Highlight) {
        reader.launch { dao.deleteHighlight(highlight.id) }
    }

    // ---- 漫画翻页 -------------------------------------------------------------------------------

    private val _page = MutableStateFlow<MangaPage?>(null)
    val page: StateFlow<MangaPage?> = _page

    private var target = 0
    private var viewport: Pair<Int, Int>? = null
    private val cache = HashMap<Int, MangaPage>()   // 只在主线程碰
    private var loader: Job? = null
    private var saveJob: Job? = null
    private var firstPageLogged = false

    /** 界面量出图片可用的像素尺寸后调用；尺寸变了（改边距）就按新尺寸重新解码。 */
    fun setViewport(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || viewport == width to height) return
        viewport = width to height
        cache.clear()
        load()
    }

    private val trail = JumpTrail<Int>()   // 跳走前的页（目录、进度条）

    /** @return false = 已经是最后一页，往后没有了 */
    fun turn(forward: Boolean): Boolean {
        val manga = (_state.value as? HostState.Ready)?.manga ?: return true
        if (forward && target >= manga.pageCount - 1) return _page.value?.index != target   // 最后一页还没显示出来时不算
        trail.turned()
        go(target + if (forward) 1 else -1)
        return true
    }

    /** 跳到别处：记住来处，返回键回去。 */
    fun jump(index: Int) {
        if (index != target) trail.leave(target)
        go(index)
    }

    /** @return 是否有「来处」可回 */
    fun back(): Boolean {
        go(trail.back() ?: return false)
        return true
    }

    private var nextVolumeTaken = false

    /** 同一套里的下一卷（卷序同书架，移出书架的跳过）；没有 = null。只给一次：连点几下不会跳过一卷。 */
    fun takeNextVolume(): String? {
        if (nextVolumeTaken) return null
        val book = (_state.value as? HostState.Ready)?.book ?: return null
        return reader.library.value?.volumeAfter(book)?.also { nextVolumeTaken = true }
    }

    fun go(index: Int) {
        val manga = (_state.value as? HostState.Ready)?.manga ?: return
        val clamped = index.coerceIn(0, manga.pageCount - 1)
        if (clamped == target && _page.value?.index == clamped) return
        target = clamped
        load()
    }

    /**
     * 单个循环、始终朝最新的 [target] 干活：先把目标页亮出来（旧页一直留到新页解码完，不闪白），
     * 再解码前后各一页备用（SPEC §5.5：当前页 ±1）。连点几下也只会停在最后的目标上。
     */
    private fun load() {
        if (loader?.isActive == true) return
        val manga = (_state.value as? HostState.Ready)?.manga ?: return
        loader = viewModelScope.launch {
            while (true) {
                val (w, h) = viewport ?: return@launch
                val want = target
                if (_page.value?.index != want || _page.value !== cache[want]) {
                    _page.value = cache[want] ?: decode(manga, want, w, h)
                    logFirstPage("manga")
                    scheduleSave()
                }
                if (target != want) continue
                val next = listOf(want + 1, want - 1).firstOrNull { it in 0 until manga.pageCount && it !in cache }
                if (next == null) break
                decode(manga, next, w, h)
            }
            // 最多留 3 页。不主动 recycle：界面可能还在画旧页，交给 GC
            cache.keys.retainAll { it in target - 1..target + 1 }
        }
    }

    private suspend fun decode(manga: MangaSession, index: Int, w: Int, h: Int): MangaPage {
        val page = withContext(Dispatchers.Default) {
            runCatching { manga.load(index, w, h) }.getOrElse { MangaPage(index, null, "这一页无法显示") }
        }
        if (viewport == w to h) cache[index] = page
        return page
    }

    // ---- 进度 ----------------------------------------------------------------------------------

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            saveNow()
        }
    }

    /** 要存的进度：章节序号、Readium 也认识的位置 JSON、漫画总页数（文字书为 null）、全书读到几成（书架显示用）。 */
    private class Progress(val chapter: Int, val json: String, val mangaPages: Int?, val fraction: Float)

    /** 当前模式下要存的进度。「原版」模式的进度由 [ReaderViewModel] 自己存。 */
    private fun progress(): Progress? {
        val ready = _state.value as? HostState.Ready ?: return null
        return when (_mode.value) {
            BookKind.MANGA -> _page.value?.index?.let { i ->
                Progress(i, locatorJson(ready, i, 0.0, null), ready.manga.pageCount, (i + 1f) / ready.manga.pageCount.coerceAtLeast(1))
            }
            BookKind.TEXT -> ready.text.page.value?.let { p ->
                Progress(
                    p.chapter,
                    locatorJson(ready, p.chapter, p.offset.toDouble() / p.chapterLength.coerceAtLeast(1), p.offset, ready.text.hintOf(p)),
                    null,
                    p.bookPage.toFloat() / p.bookPages.coerceAtLeast(1),   // 估算页码，随阅读校准
                )
            }
            BookKind.WEB -> null
        }
    }

    private fun locatorJson(ready: HostState.Ready, chapter: Int, progression: Double, charOffset: Int?, hint: PageHint? = null): String {
        val document = ready.manga.documents[chapter]
        val locations = JSONObject().put("progression", progression)
        if (charOffset != null) locations.put("charOffset", charOffset)
        if (hint != null) locations.put("page", JSONObject().put("layout", hint.key).put("index", hint.page).put("count", hint.pages))
        return JSONObject()
            .put("href", Url.fromDecodedPath(document)?.toString() ?: document)
            .put("type", "application/xhtml+xml")
            .put("locations", locations)
            .toString()
    }

    private suspend fun save(p: Progress) {
        val now = System.currentTimeMillis()
        if (p.mangaPages != null) dao.saveMangaProgress(bookId, p.chapter, p.mangaPages, p.json, now, p.fraction)
        else dao.saveLocator(bookId, p.json, p.chapter, now, p.fraction)
    }

    private suspend fun saveNow() {
        progress()?.let { withContext(Dispatchers.IO) { save(it) } }
    }

    /** 退出 / 切后台时强制写入；走进程级 scope，页面销毁也写得完。 */
    fun flush() {
        saveJob?.cancel()
        progress()?.let { reader.launch { save(it) } }
    }

    fun setMangaStyle(style: ReaderStyle) {
        viewModelScope.launch { reader.prefs.setReaderStyle(BookKind.MANGA, style) }
    }

    override fun onCleared() {
        flush()
        zip?.close()
    }

    private companion object {
        const val TAG = "Reader"
        /** 解析 / 排版 / 分页的代码改了（同样的参数排出来的页会不同）就加一：旧进度里的页号提示作废。 */
        const val LAYOUT_VERSION = 5
        const val BASE_TEXT_SP = 16f   // 字号滑块 1.0 档；和之前 Readium 的默认字号一致
        const val SAVE_DEBOUNCE_MS = 1_000L
        const val FINISHED = 0.999f
    }
}
