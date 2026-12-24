package dev.zhenlong.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShelfOrderTest {
    private fun book(id: String, seriesId: String? = null, addedAt: Long? = null) = Book(
        id = id, fileUri = "", seriesId = seriesId, title = id, author = null, fileName = "$id.epub",
        kind = BookKind.TEXT, kindOverride = null, coverPath = null, lastModified = 0, size = 0,
        locatorJson = null, pageIndex = null, pageCount = null, lastOpenedAt = null, addedAt = addedAt,
    )
    private fun single(id: String) = ShelfItem.Single(book(id))
    private fun set(id: String, vararg volumes: String) = ShelfItem.Set(Series(id, "", id, null), volumes.toList())
    private fun read(id: String, at: Long, progress: Float? = 0.5f, seriesId: String? = null) = id to ReadState(id, seriesId, at, progress)

    @Test fun readFirstByRecencyUnreadKeepOrder() {
        val items = listOf(single("a"), single("b"), single("c"), single("d"), single("e"))
        val reads = mapOf(read("d", 10), read("b", 20))
        assertEquals(listOf("b", "d", "a", "c", "e"), arrangeByRecent(items, reads).map { it.key })
    }

    @Test fun setRanksByItsMostRecentVolume() {
        val items = listOf(single("a"), set("s", "s1", "s2", "s3"), single("z"))
        val reads = mapOf(read("a", 10), read("s1", 5, seriesId = "s"), read("s3", 30, seriesId = "s"))
        assertEquals(listOf("s", "a", "z"), arrangeByRecent(items, reads).map { it.key })
    }

    @Test fun pinnedFirstLatestPinFirst() {
        val items = listOf(single("a"), single("b"), single("c"), single("d"))
        val reads = mapOf(read("d", 10))
        val pinned = mapOf("a" to 1L, "c" to 2L)
        assertEquals(listOf("c", "a", "d", "b"), arrangeByRecent(items, reads, pinned).map { it.key })
    }

    @Test fun newlyAddedFirstButBelowPinned() {
        val items = listOf(single("a"), ShelfItem.Single(book("n1", addedAt = 50)), ShelfItem.Single(book("n2", addedAt = 50)), single("p"), single("r"))
        val pinned = mapOf("p" to 1L)
        // 同一次扫描进来的两本按原顺序；都在之前读过的 r 前面、置顶的 p 后面
        assertEquals(listOf("p", "n1", "n2", "r", "a"), arrangeByRecent(items, mapOf(read("r", 40)), pinned).map { it.key })
        // 加入之后又读了 r：r 回到前面
        assertEquals(listOf("p", "r", "n1", "n2", "a"), arrangeByRecent(items, mapOf(read("r", 60)), pinned).map { it.key })
    }

    @Test fun setRanksByItsNewestVolume() {
        val books = listOf(book("a"), book("s1", "s"), book("s2", "s", addedAt = 50), book("x", addedAt = 30))
        val lib = Library(books, listOf(Series("s", "", "s", null)))
        assertEquals(listOf("s", "x", "a"), arrangeByRecent(lib.top, emptyMap()).map { it.key })
    }

    @Test fun hiddenLeaveShelfButStayInSearch() {
        val books = listOf(book("a"), book("b"), book("s1", "s"), book("s2", "s"), book("t1", "t"))
        val series = listOf(Series("s", "", "s", null), Series("t", "", "t", null))
        val marks = listOf(ShelfMark("a", null, true), ShelfMark("s1", null, true), ShelfMark("t", null, true))
        val lib = Library(books, series, marks)
        assertEquals(listOf("b", "s"), lib.top.map { it.key })
        assertEquals(listOf("s2"), (lib.top[1] as ShelfItem.Set).volumeIds)
        assertEquals(5, lib.all.size)
        assertEquals(true, lib.isHidden(book("t1", "t")))
    }

    @Test fun nothingReadKeepsOrder() {
        val items = listOf(single("a"), set("s", "s1"), single("b"))
        assertEquals(items, arrangeByRecent(items, emptyMap()))
    }

    @Test fun singleProgress() {
        assertEquals(0.3f, shelfProgress(single("a"), mapOf(read("a", 1, 0.3f)))!!, 1e-6f)
        assertNull(shelfProgress(single("a"), emptyMap()))
        assertNull(shelfProgress(single("a"), mapOf(read("a", 1, null))))   // 读过但没存过进度
    }

    @Test fun setProgressIsPositionOfMostRecentVolume() {
        val onePiece = set("op", *Array(91) { "v$it" })
        // 第 13 卷（下标 12）读到一半，之前读过第 1 卷
        val reads = mapOf(read("v0", 1, 1f), read("v12", 2, 0.5f))
        assertEquals(12.5f / 91, shelfProgress(onePiece, reads)!!, 1e-6f)
        assertNull(shelfProgress(onePiece, emptyMap()))
    }
}
