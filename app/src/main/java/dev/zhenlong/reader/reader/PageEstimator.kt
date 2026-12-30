package dev.zhenlong.reader.reader

import kotlin.math.roundToInt

/**
 * 全书的「当前页 / 总页数」。Readium 只知道当前这一章排成了几页；没翻到的章节要整章排版才知道页数，
 * 在这台设备上一章就要几百毫秒，改一次字号还得全部重来——不值。
 *
 * 所以：翻到过的章用真实页数，没翻到的按字节数比例估（比例取自已知章节），至少 1 页。
 * 漫画一章一图、字节数相近，估出来就是精确的一章一页；文字书会随阅读逐步校准。
 */
class PageEstimator(private val chapterBytes: List<Long>) {
    private val measured = arrayOfNulls<Int>(chapterBytes.size)

    /** 排版变了（字号、边距…），之前量到的页数全部作废。 */
    fun reset() = measured.fill(null)

    fun record(chapter: Int, pages: Int) {
        if (chapter in measured.indices && pages > 0) measured[chapter] = pages
    }

    /** 各章页数（量过的用真值，其余按字节估）；还没有任何章节量过时 null。 */
    private fun chapterPages(): IntArray? {
        var knownPages = 0
        var knownBytes = 0L
        for (i in measured.indices) measured[i]?.let {
            knownPages += it
            knownBytes += chapterBytes[i]
        }
        if (knownPages == 0) return null
        val pagesPerByte = if (knownBytes > 0) knownPages.toDouble() / knownBytes else 0.0
        return IntArray(measured.size) { i -> measured[i] ?: (chapterBytes[i] * pagesPerByte).roundToInt().coerceAtLeast(1) }
    }

    /** @return (全书当前页, 全书总页数)，都从 1 起；还没有任何章节量过时返回 null。 */
    fun locate(chapter: Int, pageInChapter: Int): Pair<Int, Int>? {
        if (chapter !in measured.indices) return null
        val pages = chapterPages() ?: return null
        val before = (0 until chapter).sumOf { pages[it] }
        return (before + pageInChapter.coerceIn(1, pages[chapter])) to pages.sum()
    }

    /** 第 [chapter] 章读到 [fraction]（0–1）在全书第几页。 */
    fun pageAt(chapter: Int, fraction: Double): Int? {
        val pages = chapterPages()?.getOrNull(chapter) ?: return null
        return locate(chapter, (fraction * pages).toInt() + 1)?.first
    }

    /** [locate] 反过来：全书第 [bookPage] 页（从 1 起）落在哪一章、章内第几页（从 0 起）、这章共几页。 */
    fun seek(bookPage: Int): Seek? {
        val pages = chapterPages() ?: return null
        var left = bookPage.coerceIn(1, pages.sum()) - 1
        for (i in pages.indices) {
            if (left < pages[i]) return Seek(i, left, pages[i])
            left -= pages[i]
        }
        return Seek(pages.lastIndex, pages.last() - 1, pages.last())
    }

    data class Seek(val chapter: Int, val page: Int, val pages: Int) {
        /** 章内进度（页首），没量过的章用它按字数比例定位 */
        val fraction: Double get() = page.toDouble() / pages
    }
}
