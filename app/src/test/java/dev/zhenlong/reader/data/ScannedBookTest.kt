package dev.zhenlong.reader.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ScannedBookTest {
    private val scanned = Book(
        id = "a", fileUri = "content://a", seriesId = "s", title = "新书名", author = "新作者", fileName = "a.epub", kind = BookKind.TEXT, kindOverride = null,
        coverPath = "new.jpg", lastModified = 2, size = 20, locatorJson = "旧进度", pageIndex = 1, pageCount = null,
        lastOpenedAt = 100, progress = 0.1f, addedAt = 5, fingerprint = "f2",
    )

    @Test fun progressMadeDuringScanIsKept() {
        val current = scanned.copy(
            seriesId = null, title = "旧书名", author = null, kind = BookKind.MANGA, kindOverride = BookKind.WEB, coverPath = "old.jpg", lastModified = 1, size = 10,
            locatorJson = "新进度", pageIndex = 7, pageCount = 30, lastOpenedAt = 200, progress = 0.5f, addedAt = 9, fingerprint = "f1",
        )
        val expected = scanned.copy(
            kind = BookKind.MANGA, kindOverride = BookKind.WEB, locatorJson = "新进度", pageIndex = 7, lastOpenedAt = 200, progress = 0.5f, addedAt = 9,
        )
        assertEquals(expected, scanned.withReadStateOf(current))
    }

    @Test fun newBookIsUnchanged() = assertEquals(scanned, scanned.withReadStateOf(null))
}
