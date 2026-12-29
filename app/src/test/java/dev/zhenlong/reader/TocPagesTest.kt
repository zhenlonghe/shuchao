package dev.zhenlong.reader

import dev.zhenlong.reader.reader.TocEntry
import dev.zhenlong.reader.reader.tocStartPages
import org.junit.Assert.assertEquals
import org.junit.Test

class TocPagesTest {
    private val chapters = listOf("a", "b", "c")
    private val starts = listOf(1, 10, 30)

    private fun pages(vararg entries: TocEntry, anchors: Map<Pair<Int, String>, Int> = emptyMap()) =
        tocStartPages(entries.toList(), { e -> chapters.indexOf(e.document).takeIf { it >= 0 } }) { c, anchor ->
            if (anchor == null) starts[c] else anchors[c to anchor]
        }

    @Test
    fun sectionsWithUnknownPositionStayBlank() {
        val b1 = TocEntry("第一节", 1, "b", "s1")
        val b2 = TocEntry("第二节", 1, "b", "s2")
        // 没排过版：一章只有第一项写章首页码
        assertEquals(listOf(1, 10, null, null), pages(TocEntry("A", 0, "a"), TocEntry("B", 0, "b"), b1, b2))
        // 第一项带锚点也按章首算
        assertEquals(listOf(10, null), pages(b1, b2))
        // 排过版：精确到节
        assertEquals(listOf(10, 11, 17), pages(TocEntry("B", 0, "b"), b1, b2, anchors = mapOf((1 to "s1") to 11, (1 to "s2") to 17)))
    }

    @Test
    fun entriesOutsideReadingOrderAreBlank() {
        assertEquals(listOf(null, 30), pages(TocEntry("X", 0, "x"), TocEntry("C", 0, "c")))
    }
}
