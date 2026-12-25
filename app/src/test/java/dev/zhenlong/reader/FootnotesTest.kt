package dev.zhenlong.reader

import dev.zhenlong.reader.reader.JumpTrail
import dev.zhenlong.reader.reader.text.Footnotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FootnotesTest {
    private fun extract(body: String, id: String) = Footnotes.extract("<html><body>$body</body></html>".toByteArray(), id)

    @Test fun markers() {
        for (s in listOf("[1]", "［12］", "〔二〕", "(3)", "①", "*", "注", "[注1]", "1", "1.", " [1] ", "\uFFFC")) assertTrue(s, Footnotes.isMarker(s))
        for (s in listOf("", "第一章", "见下文", "www", "chapter 2", "123456")) assertFalse(s, Footnotes.isMarker(s))
    }

    @Test fun referenceIsMidParagraphBacklinkIsAtTheStart() {
        val text = "上一段\n正文[1]还有\n [1] 注释"
        val ref = text.indexOf("[1]")
        val back = text.lastIndexOf("[1]")
        assertTrue(Footnotes.isReference(text, ref, ref + 3))
        assertFalse(Footnotes.isReference(text, back, back + 3))
        assertFalse(Footnotes.isReference(text, -1, 2))
    }

    @Test fun noteParagraphWithoutItsNumber() {
        assertEquals("中衣——贴身衬裤。", extract("""<p>正文<a href="#m2">[2]</a></p><p class="note"><a id="m2"></a><a href="a.html#w2">[2]</a> 中衣——贴身衬裤。</p><p>别的</p>""", "m2"))
        assertEquals("士麦那：旧称。", extract("""<p class="x"><a id="n1" href="#b1">[1]</a> 士麦那：旧称。</p>""", "n1"))
        assertEquals("作者注。\n第二段。", extract("""<aside epub:type="footnote" id="f"><p>作者注。</p><p>第二段。</p></aside>""", "f"))
        assertEquals("释义", extract("""<dl><dt id="d"><a href="#b">1</a></dt><dd>释义</dd></dl>""", "d"))
        assertEquals("说明", extract("""<ol><li id="l">说明 <a href="#b">↩</a></li></ol>""", "l"))
    }

    @Test fun bodyTextIsNotANote() {
        assertNull(extract("""<p><a id="p12"></a>索引指到的正文。</p>""", "p12"))
        assertNull(extract("""<div id="ch"><h1>第一章</h1><p>正文。</p></div>""", "ch"))
        assertNull(extract("<p>没有这个锚点</p>", "nope"))
        assertNull(extract("""<li id="big">${"长".repeat(4000)}</li>""", "big"))
    }

    @Test fun trailGoesBackStepByStepAndExpires() {
        val t = JumpTrail<Int>(stay = 3)
        assertNull(t.back())
        t.leave(1); t.leave(1); t.leave(5)
        assertEquals(5, t.back())
        t.turned(); t.turned()
        assertEquals(1, t.back())
        assertNull(t.back())
        t.leave(9)
        repeat(3) { t.turned() }   // 在那儿读下去了
        assertNull(t.back())
    }
}
