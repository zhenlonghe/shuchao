package dev.zhenlong.reader

import dev.zhenlong.reader.reader.isCjkBook
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookLanguageTest {
    @Test
    fun byLanguage() {
        assertTrue(isCjkBook("zh-CN", "Lover"))
        assertTrue(isCjkBook("zh_TW", "x"))
        assertTrue(isCjkBook("ja", "x"))
        assertFalse(isCjkBook("en-US", "The Old Man and the Sea"))
        assertFalse(isCjkBook(null, "Apple in China"))
    }

    @Test
    fun titleWinsOverMislabel() {
        assertTrue(isCjkBook("en", "情人"))
        assertTrue(isCjkBook(null, "ハイキュー!! 01"))
        assertTrue(isCjkBook("und", "海賊王 卷01"))
    }
}
