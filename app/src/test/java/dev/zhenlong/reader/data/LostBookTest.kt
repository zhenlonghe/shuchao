package dev.zhenlong.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LostBookTest {
    private fun book(id: String, fp: String?, opened: Long? = null, series: String? = null, size: Long = 1, modified: Long = 1, title: String = id) = Book(
        id = id, fileUri = "content://$id", seriesId = series, title = title, author = null, fileName = "$id.epub", kind = BookKind.TEXT, kindOverride = null,
        coverPath = null, lastModified = modified, size = size, locatorJson = opened?.let { """{"href":"第一章.html"}""" }, pageIndex = 3, pageCount = null,
        lastOpenedAt = opened, progress = opened?.let { 0.057f }, addedAt = null, fingerprint = fp,
    )

    private fun match(lost: List<Book>, present: List<Book>) = matchLost(lost.map { it.toLost() }, present).map { (l, b) -> l.id to b.id }

    @Test fun renamedFileIsFoundByContent() {
        assertEquals(listOf("old" to "new"), match(listOf(book("old", "f1", 5)), listOf(book("x", "f2"), book("new", "f1"))))
        assertEquals(emptyList<Any>(), match(listOf(book("old", "f1", 5)), listOf(book("x", "f2"))))
    }

    @Test fun sameAddressWinsAndPairsAreOneToOne() {
        assertEquals(listOf("a" to "a"), match(listOf(book("a", "f1")), listOf(book("b", "f1"), book("a", "changed"))))
        // 两本内容相同的都挪了：各对一本；没读过的副本先接
        assertEquals(setOf("c", "d"), match(listOf(book("a", "f"), book("b", "f")), listOf(book("c", "f"), book("d", "f"))).map { it.second }.toSet())
        assertEquals(listOf("a" to "d"), match(listOf(book("a", "f", 9)), listOf(book("c", "f", 7), book("d", "f"))))
    }

    @Test fun beforeFingerprintsFallsBackToSizeAndTime() {
        assertEquals(listOf("old" to "new"), match(listOf(book("old", null, 5, size = 7, modified = 8, title = "书")),
            listOf(book("x", "f", size = 7, modified = 8, title = "同样大的另一卷"), book("new", "g", size = 7, modified = 8, title = "书"))))
        // 坏文件（""）之间不能互相认成同一本
        assertEquals(emptyList<Any>(), match(listOf(book("old", "", 5, size = 1)), listOf(book("new", "", size = 2))))
    }

    @Test fun backupRoundTripKeepsOnlyUsedBooks() {
        val books = listOf(book("read", "f1", 100), book("plain", "f2"), book("marked", "f3"), book("v1", "f4", series = "s"), book("v2", "f5", series = "s"))
        val lost = listOf(book("gone", "f6", 50).toLost())
        val highlights = listOf(Highlight(bookId = "read", document = "c.html", startOffset = 1, endOffset = 4, color = 4, text = "「引号」\n\"q\"", createdAt = 9))
        val days = listOf(ReadingDay("read", 20_000, 61))
        val marks = listOf(ShelfMark("marked", null, true), ShelfMark("s", 7, false))
        val backup = Backup.of(books, lost, highlights, days, marks)
        assertEquals(listOf("gone", "marked", "read", "v1"), backup.books.map { it.id })
        assertEquals(backup, Backup.parse(backup.toJson()))
        assertNull(backup.highlights[0].chapterTitle)
        assertTrue(Backup.of(listOf(book("plain", "f")), emptyList(), emptyList(), emptyList(), emptyList()).isBlank)
    }

    @Test fun volumeAfter() {
        val v = listOf("卷1", "卷2", "卷10").map { book(it, null, series = "s") }
        val library = Library(v + book("单本", null), listOf(Series("s", "", "套", null)), listOf(ShelfMark("卷2", null, true)))
        assertEquals("卷10", library.volumeAfter(v[0]))   // 移出书架的跳过
        assertNull(library.volumeAfter(v[2]))
        assertNull(library.volumeAfter(book("单本", null)))
    }
}
