package dev.zhenlong.reader

import dev.zhenlong.reader.reader.text.Typography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TypographyTest {
    /** 把按中文排的区间用【】标出来，方便看。 */
    private fun mark(text: String): String {
        val out = StringBuilder()
        var last = 0
        Typography.cjkRuns(text) { s, e ->
            out.append(text, last, s).append('【').append(text, s, e).append('】')
            last = e
        }
        return out.append(text, last, text.length).toString()
    }

    @Test
    fun hanAndCjkPunctuationFormOneRun() {
        assertEquals("【我们走吧。」】", mark("我们走吧。」"))
        assertEquals("【他用】iPhone【拍照】", mark("他用iPhone拍照"))
        assertEquals("【我在】 Apple 【工作，】2024【年。】", mark("我在 Apple 工作，2024年。"))
    }

    @Test
    fun ambiguousPunctuationNextToHanIsCjk() {
        assertEquals("【他说：“走吧。”】", mark("他说：“走吧。”"))
        assertEquals("【这是——一个……问题】", mark("这是——一个……问题"))
    }

    @Test
    fun ambiguousPunctuationInsideWesternWordsStaysWestern() {
        // 中文段落里引了一句英文：撇号、英文破折号夹在字母中间，仍是西文
        assertEquals("【他说“】I don’t know—really.【”然后走了。】", mark("他说“I don’t know—really.”然后走了。"))
    }

    @Test
    fun quoteAtParagraphStartFollowsParagraphLanguage() {
        // 中文段落开头的引号后面是英文：段落以中文为主，按中文
        assertEquals("【“】Hello【”，他说，“你好。”】", mark("“Hello”，他说，“你好。”"))
        // 西文段落：一律西文
        assertEquals("“Hello,” she said. “It’s fine.”", mark("“Hello,” she said. “It’s fine.”"))
    }

    @Test
    fun paragraphsAreJudgedSeparately() {
        assertEquals("【“走吧。”】\n“Go.”", mark("“走吧。”\n“Go.”"))
    }

    @Test
    fun runsJoinAcrossParagraphBreaks() {
        assertEquals("【第一段。\n第二段。\n\u200B\n第三段】\nEnd", mark("第一段。\n第二段。\n\u200B\n第三段\nEnd"))
    }

    @Test
    fun supplementaryHan() {
        assertEquals("【𠀀字】", mark("𠀀字"))
    }

    private fun spaced(text: String): String {
        val before = HashSet<Int>()
        val after = HashSet<Int>()
        Typography.autospace(text) { i, b -> (if (b) before else after) += i }
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val n = Character.charCount(Character.codePointAt(text, i))
            if (i in before) out.append('·')
            out.append(text, i, i + n)
            if (i in after) out.append('·')
            i += n
        }
        return out.toString()
    }

    @Test
    fun autospaceBetweenHanAndLatin() {
        assertEquals("他用·iPhone·拍照", spaced("他用iPhone拍照"))
        assertEquals("2024·年·3·月", spaced("2024年3月"))
        // 源文已有空格、标点相邻、全角数字：不加
        assertEquals("我在 Apple 工作", spaced("我在 Apple 工作"))
        assertEquals("（Apple）。", spaced("（Apple）。"))
        assertEquals("第３章", spaced("第３章"))
        assertEquals("𠀀·A", spaced("𠀀A"))
    }

    @Test
    fun cjkText() {
        assertTrue(Typography.isCjkText("我在 Apple 工作"))
        assertFalse(Typography.isCjkText("The quick brown fox jumps over the lazy dog, 说."))
        assertFalse(Typography.isCjkText("1984"))
        assertTrue(Typography.isCjkText("第1章"))
    }

    @Test
    fun cjkLanguage() {
        val cn = Locale.SIMPLIFIED_CHINESE
        assertEquals("zh-Hant", Typography.cjkLanguage("zh-TW", cn).toLanguageTag())
        assertEquals("zh-Hant", Typography.cjkLanguage("zh-Hant-HK", cn).toLanguageTag())
        assertEquals("zh-Hans", Typography.cjkLanguage("zh", Locale.TRADITIONAL_CHINESE).toLanguageTag())
        assertEquals("ja", Typography.cjkLanguage("ja-JP", cn).toLanguageTag())
        // calibre 默认的 en / 没写：跟系统
        assertEquals("zh-Hant", Typography.cjkLanguage("en", Locale.TRADITIONAL_CHINESE).toLanguageTag())
        assertEquals("zh-Hans", Typography.cjkLanguage(null, Locale.US).toLanguageTag())
    }

    @Test
    fun latinLanguage() {
        assertEquals("fr-FR", Typography.latinLanguage("fr-FR").toLanguageTag())
        assertEquals("de", Typography.latinLanguage("de").toLanguageTag())
        assertEquals("en-US", Typography.latinLanguage("zh-CN").toLanguageTag())
        assertEquals("en-US", Typography.latinLanguage(null).toLanguageTag())
        assertEquals("en-US", Typography.latinLanguage("und").toLanguageTag())
    }

    @Test
    fun ornamentIsAFewSymbolsWithoutLetters() {
        for (yes in listOf("—", "* * *", "＊＊＊", "◆", "· · ·")) assertTrue(yes, Typography.isOrnament(yes))
        for (no in listOf("", " ", "\uFFFC", "\u200B", "[1]", "——完", "* * * * * * * * * *")) assertFalse(no, Typography.isOrnament(no))
    }
}
