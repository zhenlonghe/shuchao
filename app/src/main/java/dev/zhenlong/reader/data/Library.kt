package dev.zhenlong.reader.data

import dev.zhenlong.reader.scan.NaturalOrder

sealed interface ShelfItem {
    val key: String
    val title: String
    val coverPath: String?
    /** 加入书架的时间，见 [Book.addedAt]。 */
    val addedAt: Long?

    data class Single(val book: Book) : ShelfItem {
        override val key get() = book.id
        override val title get() = book.title
        override val coverPath get() = book.coverPath
        override val addedAt get() = book.addedAt
    }

    /** [volumeIds]：套内各卷，按卷序（书名自然排序）。[addedAt]：最晚加入的那一卷——来了新卷，整套排到前面。 */
    data class Set(val series: Series, val volumeIds: List<String>, override val addedAt: Long? = null) : ShelfItem {
        override val key get() = series.id
        override val title get() = series.name
        override val coverPath get() = series.coverPath
        val count get() = volumeIds.size
    }
}

/**
 * 顶层书架的顺序：置顶的最前（后置顶的在前）；其余按「最近阅读」和「加入书架」里较晚的那个时间倒序
 * （一套按套内最近读 / 最近加入的那一卷算），所以新书排在最前，之后读了别的书才往后让；
 * 两个时间都没有的（v7 之前就在库里、没读过）在后。时间相同的（同一次扫描进来的）保持原来的书名顺序。只给顶层用；套内按卷序，读漫画是顺着卷读的。
 */
fun arrangeByRecent(items: List<ShelfItem>, reads: Map<String, ReadState>, pinned: Map<String, Long> = emptyMap()): List<ShelfItem> =
    items.map { it to maxOf(lastRead(it, reads)?.lastOpenedAt ?: Long.MIN_VALUE, it.addedAt ?: Long.MIN_VALUE) }
        .sortedWith(
            // 稳定排序：时间相同的之间保持原顺序
            compareByDescending<Pair<ShelfItem, Long>> { pinned[it.first.key] ?: Long.MIN_VALUE }
                .thenByDescending { it.second },
        )
        .map { it.first }

/**
 * 封面下进度条的值（0–1），null = 不画（没读过，或者读过但还没存过进度）。
 * 一套 = (最近读的那一卷的卷序 + 那一卷的进度) / 卷数：91 卷读到第 13 卷一半 ≈ 14%。
 */
fun shelfProgress(item: ShelfItem, reads: Map<String, ReadState>): Float? {
    val read = lastRead(item, reads) ?: return null
    val progress = read.progress ?: return null
    return when (item) {
        is ShelfItem.Single -> progress
        is ShelfItem.Set -> (item.volumeIds.indexOf(read.id) + progress) / item.count
    }
}

private fun lastRead(item: ShelfItem, reads: Map<String, ReadState>): ReadState? = when (item) {
    is ShelfItem.Single -> reads[item.book.id]
    is ShelfItem.Set -> item.volumeIds.mapNotNull(reads::get).maxByOrNull { it.lastOpenedAt }
}

/**
 * 排好序的书库快照（SPEC §4 排序规则）。移出书架的（[ShelfMark.hidden]）不进 [top] / [bySeries]，只在 [all]（搜索）里。
 */
class Library(books: List<Book>, series: List<Series>, marks: List<ShelfMark> = emptyList()) {
    /** 书名自然排序；顶层书架实际显示的顺序是 [arrangeByRecent] 之后的。 */
    val top: List<ShelfItem>
    /** 置顶的项 → 置顶时间。 */
    val pinned: Map<String, Long> = marks.mapNotNull { m -> m.pinnedAt?.let { m.key to it } }.toMap()
    /** 移出书架的项（单本 / 一套 / 套内一卷的 key）。 */
    val hidden: Set<String> = marks.filter { it.hidden }.mapTo(HashSet()) { it.key }
    val bySeries: Map<String, List<ShelfItem>>
    val seriesNames: Map<String, String> = series.associate { it.id to it.name }
    val all: List<Book>
    val byId: Map<String, Book> by lazy { all.associateBy { it.id } }
    /** 读过的书。阅读时这份快照不更新，回书架后以 ReaderApp.reads 为准。 */
    val reads: Map<String, ReadState> = books.mapNotNull { b ->
        b.lastOpenedAt?.let { ReadState(b.id, b.seriesId, it, b.progress) }
    }.associateBy { it.id }

    init {
        val order = NaturalOrder()
        all = books.sortedWith(compareBy(order) { it.title })
        val grouped = all.filter { it.id !in hidden }.groupBy { it.seriesId }   // 组内沿用 all 的顺序
        top = (grouped[null].orEmpty().map { ShelfItem.Single(it) } +
            series.filter { it.id !in hidden }.mapNotNull { s -> grouped[s.id]?.let { v -> ShelfItem.Set(s, v.map { it.id }, v.mapNotNull { it.addedAt }.maxOrNull()) } })
            .sortedWith(compareBy(order) { it.title })
        bySeries = series.associate { s -> s.id to grouped[s.id].orEmpty().map { ShelfItem.Single(it) } }
    }

    /** 同一套里 [book] 的下一卷；单本 / 最后一卷 = null。 */
    fun volumeAfter(book: Book): String? {
        val volumes = bySeries[book.seriesId ?: return null].orEmpty()
        val at = volumes.indexOfFirst { it.key == book.id }
        return if (at < 0) null else volumes.getOrNull(at + 1)?.key
    }

    /** 这本书现在不在书架上：自己被移出，或者它所在的那一套被移出。 */
    fun isHidden(book: Book): Boolean = book.id in hidden || book.seriesId in hidden
}
