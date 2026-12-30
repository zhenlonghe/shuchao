package dev.zhenlong.reader.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.zhenlong.reader.ReaderApp
import dev.zhenlong.reader.data.Book
import dev.zhenlong.reader.data.Library
import dev.zhenlong.reader.data.ReadState
import dev.zhenlong.reader.data.Settings
import dev.zhenlong.reader.data.ShelfItem
import dev.zhenlong.reader.data.ShelfMark
import dev.zhenlong.reader.scan.ScanState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ShelfUi(
    val hasLibraryRoot: Boolean,
    val scan: ScanState,
    val seriesName: String?,      // 非 null = 正在一套里
    val query: String?,           // 非 null = 搜索中
    val items: List<ShelfItem>,
    val reads: Map<String, ReadState>,   // 书库快照里的阅读状态；ShelfViewModel.reads 有值时以它为准
    val page: Int,
    val pinned: Map<String, Long>,
    val hidden: Set<String>,
) {
    /** 不在书架上（自己或所在的套被移出）：只会出现在搜索结果里。 */
    fun isHidden(item: ShelfItem): Boolean = when (item) {
        is ShelfItem.Single -> item.book.id in hidden || item.book.seriesId in hidden
        is ShelfItem.Set -> item.series.id in hidden
    }
}

class ShelfViewModel(app: Application) : AndroidViewModel(app) {
    private val reader = app as ReaderApp

    private data class Nav(
        val seriesId: String? = null,
        val query: String? = null,
        val topPage: Int = 0,
        val seriesPage: Int = 0,
        val searchPage: Int = 0,
    )

    private val nav = MutableStateFlow(Nav())

    /** 读过的书：顶层书架的顺序和进度条。ReaderApp 的常驻流，回到书架时首帧就是新顺序；null 时用 [ShelfUi.reads]。 */
    val reads: StateFlow<Map<String, ReadState>?> = reader.reads

    /** null = 首次加载未完成，界面保持空白，避免闪一下空状态。 */
    val ui: StateFlow<ShelfUi?> = combine(
        reader.library.filterNotNull(),
        nav,
        reader.settings.filterNotNull(),
        reader.scanner.state,
        ::buildUi,
    ).flowOn(Dispatchers.Default).stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        // 冷启动时数据通常已由 ReaderApp 提前备好：同步给出初值，首帧直接就是书架，省掉一次空白帧
        initialValue = reader.library.value?.let { lib ->
            reader.settings.value?.let { buildUi(lib, nav.value, it, reader.scanner.state.value) }
        },
    )

    private fun buildUi(lib: Library, nav: Nav, settings: Settings, scan: ScanState): ShelfUi {
        // 套里的卷全被移出 / 删光了：回到顶层，不留一个空的套
        val seriesId = nav.seriesId?.takeIf { !lib.bySeries[it].isNullOrEmpty() }
        val (items, page) = when {
            !nav.query.isNullOrBlank() -> search(lib.all, nav.query) to nav.searchPage
            seriesId != null -> lib.bySeries.getValue(seriesId) to nav.seriesPage
            else -> lib.top to nav.topPage
        }
        // 已经有书时只说「在扫描」，进度数字不往界面上送：书架不跟着反复重组
        val shown = if (scan is ScanState.Running && lib.all.isNotEmpty()) ScanState.Running(0, 0) else scan
        return ShelfUi(settings.libraryRootUri != null, shown, seriesId?.let(lib.seriesNames::get), nav.query, items, lib.reads, page, lib.pinned, lib.hidden)
    }

    private var opening: Job? = null

    fun openSeries(id: String) {
        opening?.cancel()   // 连点两套：只进后点的那一套
        opening = viewModelScope.launch {
            reader.preloadSeries(id)
            // 刚点开搜索、没输字时也能点套：一并退出搜索，否则顶栏还是搜索框、返回要按两次
            nav.update { it.copy(seriesId = id, seriesPage = 0, query = null) }
        }
    }
    fun closeSeries() = navigate { it.copy(seriesId = null) }
    fun startSearch() = navigate { it.copy(query = "", searchPage = 0) }
    fun setQuery(q: String) = navigate { it.copy(query = q, searchPage = 0) }
    fun closeSearch() = navigate { it.copy(query = null) }

    /** 先取消还在预读的那一套：否则预读完会把人拽进去、清掉刚输入的字。 */
    private fun navigate(change: (Nav) -> Nav) {
        opening?.cancel()
        nav.update(change)
    }

    /** 搜索框露出来后再下拉：重新扫描书库（增量，没变的书不重读）。扫描中再拉会被忽略。 */
    fun rescan() {
        reader.settings.value?.libraryRootUri?.let { reader.startScan(Uri.parse(it)) }
    }

    /** 划线 / 备份写不进书库文件夹（授权只有读）：要重新选一次。 */
    val exportBlocked: StateFlow<Boolean> = reader.highlightExportBlocked

    fun setLibraryRoot(uri: Uri) {
        val resolver = reader.contentResolver
        val settings = reader.settings.value
        // 要写：划线统一导出到书库根目录的文本文件（HighlightExport）。系统选择器给的授权本来就含写，拿不到写就只拿读
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.onFailure { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        // 只释放旧书库的授权（读写都放，新版拿的是读写）；字体文件夹的授权要留着。
        // 旧书库恰好也是字体文件夹时不放：字体还要从那里读
        val fontsFolder = settings?.fontsFolderUri?.let(Uri::parse)
        settings?.libraryRootUri?.let(Uri::parse)?.takeIf { it != uri && it != fontsFolder }?.let { old ->
            val held = resolver.persistedUriPermissions.firstOrNull { it.uri == old }
            val flags = (if (held?.isReadPermission != false) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (held?.isWritePermission == true) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            runCatching { resolver.releasePersistableUriPermission(old, flags) }
        }
        viewModelScope.launch {
            reader.prefs.setLibraryRootUri(uri.toString())
            reader.startScan(uri)
            reader.exportHighlights()
        }
    }

    private val dao get() = reader.db.dao()

    /** 置顶 / 取消置顶（只有顶层书架有）。 */
    fun setPinned(item: ShelfItem, pinned: Boolean) = reader.launch {
        if (pinned) dao.upsertShelfMark(ShelfMark(item.key, System.currentTimeMillis(), hidden = false))
        else dao.deleteShelfMarks(listOf(item.key))
    }

    /** 移出书架（文件不动，搜索里还找得到）/ 加回书架。加回时连它所在的套一起放回来，否则从搜索里加回的卷还是看不到；加回的算刚加入，排到前面。 */
    fun setOnShelf(item: ShelfItem, onShelf: Boolean) = reader.launch {
        if (!onShelf) dao.upsertShelfMark(ShelfMark(item.key, pinnedAt = null, hidden = true))
        else if (item is ShelfItem.Single) dao.returnToShelf(item.book.id, item.book.seriesId, System.currentTimeMillis())
        else dao.deleteShelfMarks(listOf(item.key))
    }

    /**
     * 从书库文件夹里删掉文件（一套 = 整个文件夹），再把记录清掉；不等下次扫描。
     * [onResult]：在主线程回调；false = 删不掉（多半是老安装只拿了读授权）。
     */
    fun delete(item: ShelfItem, onResult: (Boolean) -> Unit) {
        val lib = reader.library.value ?: return
        val (uri, bookIds, seriesId) = when (item) {
            is ShelfItem.Single -> Triple(item.book.fileUri, listOf(item.book.id), null)
            is ShelfItem.Set -> Triple(item.series.folderUri, lib.all.filter { it.seriesId == item.series.id }.map { it.id }, item.series.id)
        }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val deleted = runCatching { DocumentsContract.deleteDocument(getApplication<Application>().contentResolver, Uri.parse(uri)) }
                    .onFailure { Log.w("ShelfViewModel", "delete failed: $uri", it) }
                    .getOrDefault(false)
                if (deleted) dao.forgetDeleted(bookIds, seriesId)
                deleted
            }
            onResult(ok)
        }
    }

    fun setPage(page: Int) = nav.update {
        when {
            !it.query.isNullOrBlank() -> it.copy(searchPage = page)
            it.seriesId != null -> it.copy(seriesPage = page)
            else -> it.copy(topPage = page)
        }
    }

    /** 书名 / 作者 / 文件名；按空白分词，每个词都要命中，不分大小写。查询为空时不过滤（显示原书架）。 */
    private fun search(all: List<Book>, query: String): List<ShelfItem> {
        val tokens = query.trim().lowercase().split(Regex("\\s+"))
        return all.filter { b ->
            val haystack = "${b.title}\n${b.author.orEmpty()}\n${b.fileName}".lowercase()
            tokens.all { it in haystack }
        }.map { ShelfItem.Single(it) }
    }
}
