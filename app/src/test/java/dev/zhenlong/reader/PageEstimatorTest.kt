package dev.zhenlong.reader

import dev.zhenlong.reader.reader.PageEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageEstimatorTest {
    @Test
    fun seekIsInverseOfLocate() {
        val e = PageEstimator(listOf(1000, 2000, 500))
        assertNull(e.seek(1))
        e.record(0, 4)   // 4 页 / 1000 字节 → 第 2 章估 8 页、第 3 章 2 页
        assertEquals(4 + 8 + 2, e.locate(0, 1)!!.second)
        for (p in 1..14) {
            val s = e.seek(p)!!
            assertEquals(p, e.locate(s.chapter, s.page + 1)!!.first)
        }
        assertEquals(PageEstimator.Seek(1, 0, 8), e.seek(5))
        assertEquals(0.5, e.seek(9)!!.fraction, 1e-9)
        assertEquals(PageEstimator.Seek(2, 1, 2), e.seek(99))   // 越界夹到末页
        assertEquals(PageEstimator.Seek(0, 0, 4), e.seek(0))
    }

    @Test
    fun pageAtFraction() {
        val e = PageEstimator(listOf(1000, 2000, 500))
        assertNull(e.pageAt(0, 0.5))
        e.record(0, 4)
        assertEquals(1, e.pageAt(0, 0.0))
        assertEquals(5, e.pageAt(1, 0.0))
        assertEquals(9, e.pageAt(1, 0.5))
        assertEquals(12, e.pageAt(1, 1.3))   // 估过头：夹在这一章里
        assertNull(e.pageAt(3, 0.0))
    }
}
