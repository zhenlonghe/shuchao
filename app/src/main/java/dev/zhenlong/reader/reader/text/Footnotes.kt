package dev.zhenlong.reader.reader.text

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.io.ByteArrayInputStream

/**
 * 脚注（用户 2026-12-25）：点正文里的注号，在旁边的小窗里看注释，不跳走。这里只管两件事：认出注号、把注释的文字取出来。
 *
 * 用户书里的写法很一致：注号是一个短链接（`[1]`、`〔二〕`、`(1)`、`*`、一张小图），夹在段落**中间**；
 * 注释那头也有一个长得一样的链接指回正文，但总在段落**开头**——凭这个区分「看注释」和「回正文」。
 * 拿不准的一律当普通链接跳过去。
 */
object Footnotes {
    private const val MAX_CHARS = 3000
    /** 注号：可带「注」字和括号，数字 / 圈号 / 中文数字 / 罗马数字 / 星号，或者只有一张图（U+FFFC）。 */
    private val MARKER = Regex("""[\p{P}\p{S}]{0,2}(译注|原注|校注|注释|注)?[\p{P}\p{S}]{0,2}([\d①-⑳㉑-㉟一二三四五六七八九十百〇]{1,5}|[ivxIVX]{1,6}|\uFFFC)?[\p{P}\p{S}]{0,2}""")
    private val NOTE_CLASS = Regex("(?i)note|annot|^fn")
    private val BLOCKS = setOf("p", "li", "dd", "dt", "aside", "div", "section", "blockquote", "td", "th", "tr", "h1", "h2", "h3", "h4", "h5", "h6")
    private const val BREAK = '\u2028'   // jsoup 取文字时会并掉换行，段落分隔先换成它

    fun isMarker(text: CharSequence): Boolean = text.filterNot { it.isWhitespace() }.let { it.isNotEmpty() && MARKER.matches(it) }

    /** [text] 里 [start, end) 这个链接是不是正文里的注号。在段落开头的是注释那头的回链，不算。 */
    fun isReference(text: CharSequence, start: Int, end: Int): Boolean {
        if (start !in 0 until end || end > text.length || !isMarker(text.subSequence(start, end))) return false
        var i = start - 1
        while (i >= 0 && text[i] != '\n') {
            if (!text[i].isWhitespace() && text[i] != '\u200B') return true
            i--
        }
        return false
    }

    /** 取 [id] 指着的那条注释的文字；指着的不像注释（正文、章节）或者太长 = null。 */
    fun extract(xhtml: ByteArray, id: String): String? {
        val doc = Jsoup.parse(ByteArrayInputStream(xhtml), null, "")
        val target = doc.getElementById(id) ?: doc.getElementsByAttributeValue("name", id).firstOrNull() ?: return null
        var block = generateSequence(target) { it.parent() }.firstOrNull { it.normalName() in BLOCKS } ?: return null
        if (block.normalName() == "td" || block.normalName() == "th") block = block.parent() ?: return null
        // 锚点单独占一行 / 「<dt>1</dt><dd>注释</dd>」：注释在下一个
        if (block.normalName() == "dt" || block.text().isBlank()) block = block.nextElementSibling() ?: return null
        if (block.text().length > MAX_CHARS || !looksLikeNote(block)) return null

        val copy = block.clone()
        leadingMarker(copy)?.remove()
        // 注释末尾的「↩」之类回链
        copy.select("a[href]").lastOrNull()?.takeIf { a -> a.text().isNotBlank() && a.text().none { it.isLetterOrDigit() } && copy.text().endsWith(a.text()) }?.remove()
        copy.select("br, p, li, div").forEach { it.before(TextNode(BREAK.toString())) }
        return copy.text().split(BREAK).map { it.trim { c -> c.isWhitespace() || c == '\u3000' } }.filter { it.isNotEmpty() }
            .joinToString("\n").takeIf { it.isNotEmpty() }
    }

    private fun looksLikeNote(block: Element): Boolean =
        leadingMarker(block) != null || block.normalName() in setOf("li", "aside", "dd") ||
            generateSequence(block) { it.parent() }.take(3).any { e ->
                NOTE_CLASS.containsMatchIn(e.attr("epub:type")) || e.classNames().any(NOTE_CLASS::containsMatchIn)
            }

    /** 注释开头指回正文的那个编号链接。 */
    private fun leadingMarker(block: Element): Element? {
        val link = block.select("a[href]").firstOrNull { it.text().isNotBlank() } ?: return null
        return link.takeIf { isMarker(it.text()) && block.text().trimStart().startsWith(it.text().trim()) }
    }
}
