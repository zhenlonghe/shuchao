package dev.zhenlong.reader.dict

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * 内置词典的一个文件（`tools/build_dict.py` 生成，格式见那里）：
 * "SCD1" | u32 条数 | u32 偏移 × (条数 + 1) | 记录（词头 UTF-8 + '\0' + 释义 UTF-8，按词头字节序排好）。
 * 二分查找直接在 mmap 上比字节，不整份读进堆。
 */
class DictFile(private val buf: ByteBuffer) {
    private val count: Int
    private val base: Int

    init {
        require(buf.get(0) == 'S'.code.toByte() && buf.get(1) == 'C'.code.toByte() && buf.get(2) == 'D'.code.toByte() && buf.get(3) == '1'.code.toByte()) { "不是词典文件" }
        count = buf.getInt(4)
        base = 8 + 4 * (count + 1)
    }

    operator fun get(key: String): String? {
        if (key.isEmpty()) return null
        val k = key.encodeToByteArray()
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = compare(mid, k)
            when {
                c < 0 -> lo = mid + 1
                c > 0 -> hi = mid - 1
                else -> return value(mid, k.size)
            }
        }
        return null
    }

    private fun start(i: Int) = base + buf.getInt(8 + 4 * i)

    /** 第 [i] 条的词头和 [key] 比：负 = 词头在前。 */
    private fun compare(i: Int, key: ByteArray): Int {
        var p = start(i)
        for (b in key) {
            val x = buf.get(p).toInt() and 0xFF
            if (x == 0) return -1   // 词头是 key 的前缀
            val d = x - (b.toInt() and 0xFF)
            if (d != 0) return d
            p++
        }
        return if (buf.get(p).toInt() == 0) 0 else 1
    }

    private fun value(i: Int, keyLength: Int): String {
        val from = start(i) + keyLength + 1
        val bytes = ByteArray(start(i + 1) - from)
        buf.duplicate().apply { position(from) }.get(bytes)
        return bytes.decodeToString()
    }
}

/** 一个读音（汉字 = 拼音，英文 = 音标）和它下面的义项。 */
data class Reading(val pron: String?, val senses: List<String>)

/** [via]：从哪个词跳过来的（went → go、樂 → 乐），没跳 = null。 */
data class DictEntry(val headword: String, val readings: List<Reading>, val chinese: Boolean, val via: String? = null)

/** 查词规则（纯逻辑，有单测）：选中的是汉字就逐字查《新华字典》，是一个英文单词就查英汉，必要时还原成原形。 */
class Lookup(private val hanzi: DictFile, private val english: DictFile) {

    fun lookup(text: String): List<DictEntry> {
        val han = ideographs(text)
        if (han.isNotEmpty()) return han.distinct().take(MAX_HANZI).mapNotNull { hanziEntry(it) }
        val word = englishWord(text) ?: return emptyList()
        val found = englishCandidates(word).firstOrNull { english[it] != null } ?: return emptyList()
        // 大写的词（句首的 May、专名 China）小写也有的话一起列出来
        val heads = listOf(found) + found.lowercase().takeIf { it != found && english[it] != null }.let(::listOfNotNull)
        return heads.flatMap(::englishEntries).distinctBy { it.headword }
    }

    /** 一个词头的词条，后面跟它的原形（running → run）；纯跳转的（went → go）只有原形。 */
    private fun englishEntries(head: String): List<DictEntry> {
        val (entry, refs) = parse(head, english[head] ?: return emptyList(), chinese = false)
        val targets = refs.mapNotNull { ref -> english[ref]?.let { parse(ref, it, chinese = false).first } }
        return if (entry.readings.isEmpty()) targets.map { it.copy(via = head) } else listOf(entry) + targets
    }

    private fun hanziEntry(c: String): DictEntry? {
        val value = hanzi[c] ?: return null
        val (entry, refs) = parse(c, value, chinese = true)
        if (entry.readings.isNotEmpty()) return entry
        // 繁体 → 简体
        return refs.firstNotNullOfOrNull { ref -> hanzi[ref]?.let { parse(ref, it, chinese = true).first.copy(via = c) } }
    }

    companion object {
        /** 一次最多查几个字：再多就不是「查字」了（选了一句话）。 */
        const val MAX_HANZI = 8

        /** 选区能不能查：1–[MAX_HANZI] 个汉字，或者一个英文单词。 */
        fun canLookUp(text: String): Boolean {
            val han = ideographs(text)
            if (han.isNotEmpty()) return han.distinct().size <= MAX_HANZI
            return englishWord(text) != null
        }

        private fun ideographs(text: String): List<String> =
            text.codePoints().filter { Character.isIdeographic(it) }.toArray().map { String(Character.toChars(it)) }

        /** 去掉两头的标点，剩下的得是一个英文单词（可带撇号、连字符）。 */
        internal fun englishWord(text: String): String? {
            val t = text.replace('’', '\'').replace('‘', '\'').trim { !it.isLetter() }
            return t.takeIf { it.isNotEmpty() && it.length <= 40 && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c == '\'' || c == '-' } }
        }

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
            var pron: String? = null
            var senses = mutableListOf<String>()
            fun flush() {
                if (pron != null || senses.isNotEmpty()) readings += Reading(pron, senses)
            }
            for (line in value.lineSequence()) {
                when {
                    line.startsWith("#") -> {
                        flush()
                        pron = line.substring(1)
                        senses = mutableListOf()
                    }
                    line.startsWith("=") -> refs += line.substring(1)
                    line.isNotBlank() -> senses += line
                }
            }
            flush()
            return DictEntry(headword, readings, chinese) to refs
        }
    }
}

/**
 * 内置的两本词典。APK 里的文件是压缩的，第一次查词时解到 noBackupFilesDir 再 mmap
 * （两本共 ≈ 6.4MB，只解一次；之后查词只是 mmap 上的二分查找）。装了新版本按 lastUpdateTime 重新解一次。
 */
class Dictionaries(private val context: Context) {
    private val mutex = Mutex()
    private var lookup: Lookup? = null

    suspend fun lookup(text: String): List<DictEntry> = withContext(Dispatchers.IO) {
        val l = mutex.withLock { lookup ?: open().also { lookup = it } }
        l.lookup(text)
    }

    private fun open(): Lookup {
        val dir = File(context.noBackupFilesDir, "dict")
        val stamp = File(dir, ".stamp")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        if (!stamp.exists() || stamp.readText() != version) {
            dir.deleteRecursively()
            dir.mkdirs()
            for (name in FILES) {
                val tmp = File(dir, "$name.tmp")
                context.assets.open("dict/$name").use { input -> tmp.outputStream().use { input.copyTo(it, 64 * 1024) } }
                tmp.renameTo(File(dir, name))
            }
            stamp.writeText(version)
        }
        fun map(name: String) = FileChannel.open(File(dir, name).toPath(), StandardOpenOption.READ).use {
            DictFile(it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()))
        }
        return Lookup(map("hanzi.dict"), map("english.dict"))
    }

    private companion object {
        val FILES = listOf("hanzi.dict", "english.dict")
    }
}
