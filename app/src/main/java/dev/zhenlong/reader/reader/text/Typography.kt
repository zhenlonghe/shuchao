package dev.zhenlong.reader.reader.text

import java.util.Locale

/**
 * 排版规则里和平台无关的部分（纯函数，有单测）。依据：
 * - 中文：W3C《中文排版需求》（clreq）—— 中文语境里的引号、破折号、省略号是全角的；两端对齐的空白摊在字与字之间，西文词内不加字距；
 *   相邻标点挤压；繁体书用繁体的标点位置（居中）
 * - 西文：Bringhurst《The Elements of Typographic Style》—— 段首缩进一个 em、标题后第一段齐头；按语言断字；不加字距
 */
object Typography {
    /**
     * 汉字、假名、谚文、CJK 标点与全角形式：中文排版里按「一个字一格」处理的字。
     * 两端对齐时这些字之间加字距（[CjkRun]），西文字母之间不加。
     */
    fun isCjk(cp: Int): Boolean = when (cp) {
        in 0x1100..0x11FF,          // 谚文字母
        in 0x2E80..0x2FFF,          // 部首、汉字结构符
        in 0x3000..0x303F,          // CJK 标点：、。「」『』《》〈〉【】〔〕…
        in 0x3040..0x31FF,          // 假名、注音
        in 0x3200..0x33FF,          // 带圈 / 组合字符
        in 0x3400..0x4DBF,          // 扩展 A
        in 0x4E00..0x9FFF,          // 基本区
        in 0xA960..0xA97F,
        in 0xAC00..0xD7AF,          // 谚文音节
        in 0xF900..0xFAFF,          // 兼容汉字
        in 0xFE10..0xFE1F,          // 竖排标点
        in 0xFE30..0xFE4F,          // CJK 兼容形式
        in 0xFF00..0xFF60,          // 全角 ASCII：，！？：；（）
        in 0xFFE0..0xFFE6,
        in 0x20000..0x3FFFF,        // 扩展 B 起
        -> true
        else -> false
    }

    /**
     * 宽度要看语境的标点（Unicode 的 East Asian Ambiguous）：引号、破折号、省略号。在中文里是全角，
     * 在西文里是窄的。系统默认字体（Roboto）里它们都是西文字形，中文书里的「——」会断成两截、「……」点在基线上、
     * 「“”」比汉字窄一截还偏向一边——所以在中文语境里要连同前后的汉字一起交给中文字体画（见 [cjkRuns]）。
     */
    fun isAmbiguousPunct(c: Char): Boolean = when (c) {
        '‘', '’', '“', '”',   // ‘’“”
        '—', '―',                       // — ―
        '‥', '…', '⋯',             // ‥ … ⋯
        -> true
        else -> false
    }

    /** 西文的字母和数字（判断撇号是不是夹在词里）。 */
    private fun isWordChar(c: Char) = c.isLetterOrDigit() && !isCjk(c.code)

    /**
     * 一段（[start, end)）是不是以中文为主。按宽度粗算：一个汉字约等于三个西文字母。
     * 中文段首缩进两字、语境不明的引号按全角；西文段缩进一个 em。
     */
    fun isCjkText(text: CharSequence, start: Int = 0, end: Int = text.length): Boolean {
        var cjk = 0
        var letters = 0
        var i = start
        while (i < end) {
            val cp = Character.codePointAt(text, i)
            if (isCjk(cp)) cjk++ else if (Character.isLetterOrDigit(cp)) letters++
            i += Character.charCount(cp)
        }
        return cjk > 0 && cjk * 3 >= letters
    }

    /**
     * 正文里所有「按中文排」的连续区间 [start, end)：汉字等（[isCjk]）加上处在中文语境里的 [isAmbiguousPunct]，回调 [run]。
     *
     * 一串连着的语境标点（如「——」「……」「”」」）算中文，当且仅当：紧挨着它的前一个或后一个字是中文；
     * 或者所在段落以中文为主、且它没有两边都夹在西文字母里（「don’t」的撇号、「well—known」的连字线仍按西文）。
     *
     * 只隔着换行、零宽空格（撑空行用）的两串并成一串：它们按什么字体都一样。一章纯中文的书因此只有寥寥几串——
     * 每一串是一个 span，SpannableStringBuilder 挂 span 是平方级的，每段一个的话解析慢几十毫秒。
     */
    fun cjkRuns(text: CharSequence, run: (start: Int, end: Int) -> Unit) {
        var from = -1
        var to = -1
        rawCjkRuns(text) { s, e ->
            if (from >= 0 && (to until s).all { text[it] == '\n' || text[it] == '\u200B' }) {
                to = e
            } else {
                if (from >= 0) run(from, to)
                from = s
                to = e
            }
        }
        if (from >= 0) run(from, to)
    }

    private fun rawCjkRuns(text: CharSequence, run: (start: Int, end: Int) -> Unit) {
        val n = text.length
        var paraStart = 0
        var paraCjk = false
        var paraEnd = -1
        var runStart = -1
        var i = 0
        while (i < n) {
            if (i > paraEnd) {
                paraStart = i
                paraEnd = indexOf(text, '\n', i).let { if (it < 0) n else it }
                paraCjk = isCjkText(text, paraStart, paraEnd)
            }
            val c = text[i]
            val cp = Character.codePointAt(text, i)
            val width = Character.charCount(cp)
            val inRun = when {
                isCjk(cp) -> true
                isAmbiguousPunct(c) -> {
                    var j = i
                    while (j < n && isAmbiguousPunct(text[j])) j++
                    val before = if (i > 0) text[i - 1] else '\n'
                    val after = if (j < n) text[j] else '\n'
                    val cjk = (i > 0 && isCjk(Character.codePointBefore(text, i))) ||
                        (j < n && isCjk(Character.codePointAt(text, j))) ||
                        (paraCjk && !(isWordChar(before) && isWordChar(after)))
                    if (cjk) {
                        if (runStart < 0) runStart = i
                    } else if (runStart >= 0) {
                        run(runStart, i)
                        runStart = -1
                    }
                    i = j
                    continue
                }
                else -> false
            }
            if (inRun) {
                if (runStart < 0) runStart = i
            } else if (runStart >= 0) {
                run(runStart, i)
                runStart = -1
            }
            i += width
        }
        if (runStart >= 0) run(runStart, n)
    }

    /** 汉字、假名、谚文这类「字」（不含标点、全角字母数字）：和西文字母 / 数字相邻时两者之间加空白。 */
    private fun isIdeographic(cp: Int) = isCjk(cp) && Character.isLetterOrDigit(cp) && cp !in 0xFF00..0xFFEF

    private fun isWestern(cp: Int) = Character.isLetterOrDigit(cp) && !isCjk(cp)

    /**
     * 中西文间距（clreq：汉字与西文字母、阿拉伯数字之间留四分之一个汉字宽的空白）：
     * 找出所有直接相邻（中间没有空格）的汉字—西文边界。空白加在汉字那一侧：回调 [at] = 汉字的位置，
     * [before] = 空白在这个汉字前面（西文在左）。源文已经用空格隔开的不重复加。
     */
    fun autospace(text: CharSequence, at: (index: Int, before: Boolean) -> Unit) {
        var i = 0
        var prev = -1
        var prevAt = -1
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (prev >= 0) {
                if (isIdeographic(prev) && isWestern(cp)) at(prevAt, false)
                else if (isWestern(prev) && isIdeographic(cp)) at(i, true)
            }
            prev = cp
            prevAt = i
            i += Character.charCount(cp)
        }
    }

    /** 一行小节花饰：「—」「* * *」「◆」——几个符号，没有字、数字、图。 */
    fun isOrnament(line: CharSequence): Boolean {
        val marks = line.filterNot { it.isWhitespace() || it == '\u00A0' }
        return marks.length in 1..ORNAMENT_MAX_CHARS && marks.none { it.isLetterOrDigit() || it == '\uFFFC' || it == '\u200B' }
    }

    private const val ORNAMENT_MAX_CHARS = 9

    private fun indexOf(text: CharSequence, c: Char, from: Int): Int {
        for (i in from until text.length) if (text[i] == c) return i
        return -1
    }

    /**
     * 中文部分用的语言：决定简繁字形和标点位置（简体标点靠左下、繁体居中）。
     * 书里写了中日韩的语言就用它；否则（没写，或者 calibre 默认的 en）跟系统，系统也不是中日韩就当简体中文。
     */
    fun cjkLanguage(bookLanguage: String?, system: Locale): Locale {
        fun cjkOf(tag: String?): Locale? {
            if (tag.isNullOrBlank()) return null
            val l = Locale.forLanguageTag(tag.trim().replace('_', '-'))
            return when (l.language) {
                "zh" -> {
                    val hant = l.script == "Hant" || (l.script.isEmpty() && l.country in setOf("TW", "HK", "MO"))
                    Locale.forLanguageTag(if (hant) "zh-Hant" else "zh-Hans")
                }
                "ja", "ko" -> Locale(l.language)
                else -> null
            }
        }
        return cjkOf(bookLanguage) ?: cjkOf(system.toLanguageTag()) ?: Locale.forLanguageTag("zh-Hans")
    }

    /** 西文部分用的语言：决定断字规则。书里写的是西文语言就用它，否则英文。 */
    fun latinLanguage(bookLanguage: String?): Locale {
        val l = bookLanguage?.takeIf { it.isNotBlank() }?.let { Locale.forLanguageTag(it.trim().replace('_', '-')) }
        return if (l == null || l.language.isEmpty() || l.language in setOf("zh", "ja", "ko", "und")) Locale.US else l
    }
}
