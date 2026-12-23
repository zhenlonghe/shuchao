package dev.zhenlong.reader.dict

import android.content.Context
import android.icu.text.Transliterator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.InflaterInputStream

/**
 * 内置词典的一个文件（`tools/build_dict.py` 生成，格式见那里）：记录按词头的 UTF-8 字节序排好、切成 ≈ 64KB 的块各自压缩，
 * 文件头里有每块的第一个词头。查一个词 = 在 mmap 上二分找到块 → 解开这一块 → 顺着找；整份从不进堆。
 */
class DictFile(private val buf: ByteBuffer) {
    private val blocks: Int
    /** 最近解开的一块：分词时连着查的往往在同一块里。 */
    @Volatile private var cached: Pair<Int, ByteArray>? = null

    init {
        require("SCD2".indices.all { buf.get(it) == "SCD2"[it].code.toByte() }) { "不是词典文件" }
        blocks = buf.getInt(4)
    }

    private fun blockOffset(i: Int) = buf.getInt(8 + 4 * i)
    private fun keyOffset(i: Int) = buf.getInt(8 + 4 * (blocks + 1) + 4 * i)

    operator fun get(key: String): String? {
        if (key.isEmpty()) return null
        val k = key.encodeToByteArray()
        // 第一个词头 ≤ key 的最后一块
        var lo = 0
        var hi = blocks - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (compareFirst(mid, k) <= 0) lo = mid + 1 else hi = mid - 1
        }
        if (hi < 0) return null
        val data = block(hi)
        var p = 0
        while (p < data.size) {
            val keyEnd = data.indexOfZero(p)
            val valueEnd = data.indexOfZero(keyEnd + 1)
            if (keyEnd - p == k.size && k.indices.all { data[p + it] == k[it] }) return data.decodeToString(keyEnd + 1, valueEnd)
            p = valueEnd + 1
        }
        return null
    }

    /** 第 [i] 块的第一个词头和 [key] 比（无符号字节序）：负 = 词头在前。 */
    private fun compareFirst(i: Int, key: ByteArray): Int {
        val from = keyOffset(i)
        val length = keyOffset(i + 1) - from
        for (n in 0 until minOf(length, key.size)) {
            val d = (buf.get(from + n).toInt() and 0xFF) - (key[n].toInt() and 0xFF)
            if (d != 0) return d
        }
        return length - key.size
    }

    private fun block(i: Int): ByteArray {
        cached?.let { (n, data) -> if (n == i) return data }
        val packed = ByteArray(blockOffset(i + 1) - blockOffset(i))
        buf.duplicate().apply { position(blockOffset(i)) }.get(packed)
        val data = InflaterInputStream(packed.inputStream()).use { it.readBytes() }
        cached = i to data
        return data
    }

    private fun ByteArray.indexOfZero(from: Int): Int {
        var i = from
        while (this[i] != 0.toByte()) i++
        return i
    }
}

/** 一个义项；[notes] = 它的例句、书证、近反义词。 */
data class Sense(val text: String, val notes: List<String> = emptyList())

/** 一个读音（汉字 = 拼音，英文 = 音标）和它下面的义项。[source]：出自另一本词典（教育部辞典、WordNet），主词典 = null。 */
data class Reading(val pron: String?, val senses: List<Sense>, val source: String? = null)

/** [via]：从哪个词跳过来的（went → go、樂 → 乐），没跳 = null。 */
data class DictEntry(val headword: String, val readings: List<Reading>, val chinese: Boolean, val via: String? = null)

/**
 * 查词规则（纯逻辑，有单测）。中文：整个选区是一个词就查词，不是就切成词典里有的词和单字；
 * 英文：一个单词（必要时还原成原形、拆连字符和前后缀）或一个短语。
 * [simplify]：繁体 → 简体，词典里查不到原样的词时用。
 */
class Lookup(private val chinese: DictFile, private val english: DictFile, private val simplify: (String) -> String = { it }) {

    fun lookup(text: String): List<DictEntry> {
        val han = ideographs(text)
        if (han.isNotEmpty()) return if (han.size > MAX_HANZI) emptyList() else chineseEntries(han)
        val words = englishWords(text) ?: return emptyList()
        return if (words.size == 1) wordEntries(words[0]) else phraseEntries(words)
    }

    // ---- 中文 ----

    private fun chineseEntries(han: List<String>): List<DictEntry> {
        val out = mutableListOf<DictEntry>()
        var i = 0
        while (i < han.size) {
            // 从这里起词典里最长的词；一个词都没有就是单字
            val hit = (han.size downTo i + 1).firstNotNullOfOrNull { end -> chineseEntry(han.subList(i, end).joinToString(""))?.let { it to end } }
            hit?.let { out += it.first }
            i = hit?.second ?: (i + 1)
        }
        return out.distinctBy { it.headword }
    }

    private fun chineseEntry(word: String): DictEntry? {
        val key = word.takeIf { chinese[it] != null } ?: simplify(word).takeIf { it != word && chinese[it] != null } ?: return null
        val (entry, refs) = parse(key, chinese[key]!!, chinese = true)
        if (entry.readings.isNotEmpty()) return if (key == word) entry else entry.copy(via = word)
        // 繁体 → 简体
        return refs.firstNotNullOfOrNull { ref -> chinese[ref]?.let { parse(ref, it, chinese = true).first.copy(via = word) } }
    }

    // ---- 英文 ----

    private fun wordEntries(word: String): List<DictEntry> {
        find(englishCandidates(word))?.let { return withLowercase(it) }
        if ('-' in word) {
            // sun-burned：先当一个词（sunburned），再拆开各查各的
            find(englishCandidates(word.replace("-", "")))?.let { return withLowercase(it) }
            return word.split('-').filter { it.isNotEmpty() }.flatMap(::wordEntries).distinctBy { it.headword }
        }
        // 词典没收的派生词（fishless、uncramp）：查去掉前后缀的词，标明是从哪个词来的
        val base = find(derivationBases(word).flatMap(::englishCandidates)) ?: return emptyList()
        return englishEntries(base).map { it.copy(via = it.via ?: word) }
    }

    private fun phraseEntries(words: List<String>): List<DictEntry> {
        val rest = words.drop(1).joinToString(" ")
        val firsts = englishCandidates(words[0])
        // gave up → give up：第一个词换成原形
        val lemmas = firsts.flatMap { w -> english[w]?.let { parse(w, it, chinese = false).second }.orEmpty() }
        val found = find((firsts + lemmas).flatMap { listOf("$it $rest", "$it ${rest.lowercase()}") })
        return if (found != null) englishEntries(found) else words.flatMap(::wordEntries).distinctBy { it.headword }
    }

    private fun find(candidates: List<String>): String? = candidates.firstOrNull { english[it] != null }

    /** 大写的词（句首的 May、专名 China）小写也有的话一起列出来。 */
    private fun withLowercase(found: String): List<DictEntry> {
        val heads = listOf(found) + found.lowercase().takeIf { it != found && english[it] != null }.let(::listOfNotNull)
        return heads.flatMap(::englishEntries).distinctBy { it.headword }
    }

    /** 一个词头的词条，后面跟它的原形（running → run）；纯跳转的（went → go）只有原形。 */
    private fun englishEntries(head: String): List<DictEntry> {
        val (entry, refs) = parse(head, english[head] ?: return emptyList(), chinese = false)
        val targets = refs.mapNotNull { ref -> english[ref]?.let { parse(ref, it, chinese = false).first } }
        return if (entry.readings.isEmpty()) targets.map { it.copy(via = head) } else listOf(entry) + targets
    }

    companion object {
        /** 一次最多查几个字（长的成语、俗语也就这么长）：再多就不是「查词」了（选了一句话）。 */
        const val MAX_HANZI = 12
        private const val MAX_WORDS = 5

        /** 选区能不能查：1–[MAX_HANZI] 个汉字，或者 1–[MAX_WORDS] 个英文单词。 */
        fun canLookUp(text: String): Boolean {
            val han = ideographs(text)
            return if (han.isNotEmpty()) han.size <= MAX_HANZI else englishWords(text) != null
        }

        private fun ideographs(text: String): List<String> =
            text.codePoints().filter { Character.isIdeographic(it) }.toArray().map { String(Character.toChars(it)) }

        private val SPACES = Regex("\\s+")

        /** 选中的英文单词（一个，或一个短语里的几个）；中间夹着标点、数字的不算 = null。 */
        internal fun englishWords(text: String): List<String>? {
            val words = text.trim { !it.isLetter() }.split(SPACES)
            if (words.size > MAX_WORDS) return null
            return words.map { w -> englishWord(w)?.takeIf { it.length == w.length } ?: return null }
        }

        /** 去掉两头的标点，剩下的得是一个英文单词（可带撇号、连字符）。 */
        internal fun englishWord(text: String): String? {
            val t = text.replace('’', '\'').replace('‘', '\'').replace('‐', '-').replace('‑', '-').trim { !it.isLetter() }
            return t.takeIf { it.isNotEmpty() && it.length <= 40 && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c == '\'' || c == '-' } }
        }

        /** 去掉构词的前后缀剩下的词（至少三个字母）。 */
        internal fun derivationBases(word: String): List<String> {
            val w = word.lowercase().removeSuffix("'s")
            val stems = DERIVED_SUFFIXES.filter { (suffix, _) -> w.endsWith(suffix) }.map { (suffix, r) -> w.dropLast(suffix.length) + r }
            val bare = DERIVED_PREFIXES.filter { w.startsWith(it) }.map { w.drop(it.length) }
            return (stems + bare).filter { it.length >= 3 }
        }

        private val DERIVED_SUFFIXES = listOf("iness" to "y", "ness" to "", "less" to "", "like" to "", "ful" to "")
        private val DERIVED_PREFIXES = listOf("un", "re", "non", "over", "mis")

        /** 依次试：原样、小写、首字母大写；去掉所有格；再按常见的词尾变化还原（表里没收的变形）。 */
        internal fun englishCandidates(word: String): List<String> {
            val out = LinkedHashSet<String>()
            fun add(w: String) {
                if (w.length < 1) return
                out += w
                out += w.lowercase()
                out += w.lowercase().replaceFirstChar { it.uppercase() }
            }
            add(word)
            val lower = word.lowercase()
            val base = lower.removeSuffix("'s").removeSuffix("'")
            add(base)
            fun undouble(stem: String) = if (stem.length >= 3 && stem.last() == stem[stem.length - 2] && stem.last() !in "aeiou") stem.dropLast(1) else null
            for ((suffix, replacements) in SUFFIXES) {
                if (base.length > suffix.length + 1 && base.endsWith(suffix)) {
                    val stem = base.dropLast(suffix.length)
                    replacements.forEach { add(stem + it) }
                    if (suffix in DOUBLING) undouble(stem)?.let(::add)
                }
            }
            return out.toList()
        }

        private val SUFFIXES = listOf(
            "ies" to listOf("y"), "ied" to listOf("y"), "ier" to listOf("y"), "iest" to listOf("y"),
            "es" to listOf("", "e"), "s" to listOf(""),
            "ed" to listOf("", "e"), "ing" to listOf("", "e"),
            "er" to listOf("", "e"), "est" to listOf("", "e"),
            "ly" to listOf(""),
        )
        private val DOUBLING = setOf("ed", "ing", "er", "est")

        /** 释义文本 → 词条 + 「另见」的词头。 */
        internal fun parse(headword: String, value: String, chinese: Boolean): Pair<DictEntry, List<String>> {
            val readings = mutableListOf<Reading>()
            val refs = mutableListOf<String>()
            var source: String? = null
            var pron: String? = null
            var senses = mutableListOf<Sense>()
            fun flush() {
                if (pron != null || senses.isNotEmpty()) readings += Reading(pron, senses, source)
                pron = null
                senses = mutableListOf()
            }
            for (line in value.lineSequence()) {
                when {
                    line.startsWith("#") -> {
                        flush()
                        pron = line.substring(1)
                    }
                    line.startsWith("@") -> {
                        flush()
                        source = line.substring(1)
                    }
                    line.startsWith("=") -> refs += line.substring(1)
                    line.startsWith("+") -> senses.removeLastOrNull()?.let { senses += it.copy(notes = it.notes + line.substring(1)) }
                    line.isNotBlank() -> senses += Sense(line)
                }
            }
            flush()
            return DictEntry(headword, readings, chinese) to refs
        }
    }
}

/** 内置的两本词典：在 APK 里不压缩存放（build.gradle.kts 的 noCompress），直接 mmap APK 里那一段，不占额外磁盘、不用解压。 */
class Dictionaries(private val context: Context) {
    private val lookup by lazy {
        // 0.3 及以前解到这里过，删掉
        File(context.noBackupFilesDir, "dict").deleteRecursively()
        Lookup(map("chinese.dict"), map("english.dict")) { toSimplified.transliterate(it) }
    }
    private val toSimplified by lazy { Transliterator.getInstance("Traditional-Simplified") }

    suspend fun lookup(text: String): List<DictEntry> = withContext(Dispatchers.IO) { lookup.lookup(text) }

    private fun map(name: String): DictFile = context.assets.openFd("dict/$name").use { fd ->
        FileInputStream(fd.fileDescriptor).use { DictFile(it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)) }
    }
}
