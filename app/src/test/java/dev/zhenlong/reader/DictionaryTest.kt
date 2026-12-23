package dev.zhenlong.reader

import dev.zhenlong.reader.dict.DictFile
import dev.zhenlong.reader.dict.Lookup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.DeflaterOutputStream

class DictionaryTest {

    /** 和 tools/build_dict.py 的 write() 同一个格式；[perBlock] 条一块。 */
    private fun dict(vararg entries: Pair<String, String>, perBlock: Int = 2): DictFile {
        val items = entries.map { it.first.encodeToByteArray() to it.second.encodeToByteArray() }
            .sortedWith { a, b -> java.util.Arrays.compareUnsigned(a.first, b.first) }
        val chunks = items.chunked(perBlock)
        val firsts = chunks.map { it.first().first }
        val blocks = chunks.map { chunk ->
            val packed = ByteArrayOutputStream()
            DeflaterOutputStream(packed).use { out -> for ((k, v) in chunk) { out.write(k); out.write(0); out.write(v); out.write(0) } }
            packed.toByteArray()
        }
        val keyOffsets = firsts.runningFold(8 + 8 * (chunks.size + 1)) { at, k -> at + k.size }
        val blockOffsets = blocks.runningFold(keyOffsets.last()) { at, b -> at + b.size }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            write("SCD2".toByteArray())
            writeInt(chunks.size)
            (blockOffsets + keyOffsets).forEach(::writeInt)
            (firsts + blocks).forEach { write(it) }
        }
        return DictFile(ByteBuffer.wrap(out.toByteArray()))
    }

    private val hanzi = dict(
        "乐" to "#lè\n快活\n喜欢\n#yuè\n音乐",
        "樂" to "=乐",
        "中" to "#zhōng\n里，内",
        "𠀀" to "#qiū\n古同「丘」",   // 扩展 B 区：UTF-8 4 字节，码点序 ≠ UTF-16 序
        "丘" to "#qiū\n小土山",
        "快乐" to "#kuài lè\n感到幸福\n+近义：高兴、愉快\n@教育部\n#kuài lè\n歡樂",
        "快" to "#kuài\n速度高",
        "踌躇" to "#chóu chú\n犹豫",
    )
    private val english = dict(
        "go" to "#gəʊ\nvi. 去",
        "went" to "=go",
        "run" to "#rʌn\nvi. 跑",
        "running" to "#'rʌniŋ\nn. 赛跑\n=run",
        "stop" to "#stɒp\nv. 停止",
        "study" to "#'stʌdi\nn. 学习",
        "China" to "n. 中国",
        "china" to "n. 瓷器",
        "don't" to "abbr. 不要",
        "a" to "art. 一个",
        "give" to "v. 给",
        "gave" to "=give",
        "give up" to "放弃",
        "sunburned" to "adj. 晒黑的",
        "fish" to "n. 鱼",
        "deep" to "adj. 深",
        "crease" to "n. 折痕",
    )
    private val lookup = Lookup(hanzi, english) { it.replace('躊', '踌') }

    @Test
    fun binarySearchFindsEveryKeyAndNothingElse() {
        for (k in listOf("乐", "樂", "中", "𠀀", "丘")) assertTrue(k, hanzi[k] != null)
        for (k in listOf("go", "went", "run", "running", "a", "don't")) assertTrue(k, english[k] != null)
        assertNull(english["g"])
        assertNull(english["goes"])
        assertNull(english["runningx"])
        assertNull(english[""])
        assertNull(hanzi["国"])
    }

    @Test
    fun hanziPerCharacterWithReadingsAndTraditionalRedirect() {
        val r = lookup.lookup("乐中")
        assertEquals(listOf("乐", "中"), r.map { it.headword })
        assertEquals(listOf("lè", "yuè"), r[0].readings.map { it.pron })
        assertEquals(listOf("快活", "喜欢"), r[0].readings[0].senses.map { it.text })

        val t = lookup.lookup("「樂」").single()
        assertEquals("乐", t.headword)
        assertEquals("樂", t.via)
        assertEquals("小土山", lookup.lookup("丘").single().readings.single().senses.single().text)
        assertEquals("qiū", lookup.lookup("𠀀").single().readings.single().pron)
    }

    @Test
    fun chineseWordsBeforeCharacters() {
        val r = lookup.lookup("快乐").single()
        assertEquals("快乐", r.headword)
        assertEquals(listOf(null, "教育部"), r.readings.map { it.source })
        assertEquals(listOf("近义：高兴、愉快"), r.readings[0].senses.single().notes)
        // 不是一个词：切成里面最长的词 + 单字
        assertEquals(listOf("中", "快乐", "丘"), lookup.lookup("中快乐丘").map { it.headword })
        val t = lookup.lookup("躊躇").single()
        assertEquals("踌躇", t.headword)
        assertEquals("躊躇", t.via)
    }

    @Test
    fun englishPhrasesHyphensAndDerivedWords() {
        assertEquals(listOf("give up"), lookup.lookup("gave\nup").map { it.headword })
        assertEquals(listOf("stop", "run"), lookup.lookup("stop run").map { it.headword })
        assertEquals(listOf("sunburned"), lookup.lookup("sun-burned").map { it.headword })
        assertEquals(listOf("deep", "crease"), lookup.lookup("deep-creased").map { it.headword })
        val fishless = lookup.lookup("fishless").single()
        assertEquals("fish", fishless.headword)
        assertEquals("fishless", fishless.via)
        assertTrue(lookup.lookup("unless").isEmpty())   // 去掉前后缀剩不到三个字母的不算
    }

    @Test
    fun englishLemmaAndRedirects() {
        assertEquals(listOf("go"), lookup.lookup("went").map { it.headword })
        assertEquals("went", lookup.lookup("went").single().via)
        assertEquals(listOf("running", "run"), lookup.lookup("Running,").map { it.headword })
        assertEquals(listOf("stop"), lookup.lookup("stopped").map { it.headword })
        assertEquals(listOf("study"), lookup.lookup("studies").map { it.headword })
        assertEquals(listOf("go"), lookup.lookup("goes").map { it.headword })
        assertEquals(listOf("China", "china"), lookup.lookup("China").map { it.headword })
        assertEquals(listOf("china"), lookup.lookup("china").map { it.headword })
        assertEquals(listOf("don't"), lookup.lookup("don’t").map { it.headword })
        assertEquals(listOf("go"), lookup.lookup("Go's").map { it.headword })
        assertTrue(lookup.lookup("xyzzy").isEmpty())
    }

    @Test
    fun whatCanBeLookedUp() {
        assertTrue(Lookup.canLookUp("乐"))
        assertTrue(Lookup.canLookUp("“快乐”"))
        assertTrue(Lookup.canLookUp("running."))
        assertTrue(Lookup.canLookUp("two words"))
        assertFalse(Lookup.canLookUp("one, two"))
        assertFalse(Lookup.canLookUp("this is more than five words"))
        assertFalse(Lookup.canLookUp("123"))
        assertFalse(Lookup.canLookUp("，"))
        assertFalse(Lookup.canLookUp("中华人民共和国中央人民政府今天成立了"))
    }

    /** 真词典的抽查：没生成 assets/dict 时跳过。 */
    @Test
    fun builtInDictionaries() {
        val dir = File("src/main/assets/dict")
        if (!File(dir, "chinese.dict").exists()) return
        fun load(name: String) = DictFile(ByteBuffer.wrap(File(dir, name).readBytes()))
        val real = Lookup(load("chinese.dict"), load("english.dict"))
        assertTrue(real.lookup("的").single().readings.size >= 2)
        assertEquals("乐", real.lookup("樂").single().headword)
        assertTrue(real.lookup("went").any { it.headword == "go" })
        assertTrue(real.lookup("am").any { it.headword == "be" })
        assertEquals(listOf("children", "child"), real.lookup("children").map { it.headword })
        assertEquals("踽踽独行", real.lookup("踽踽独行").single().headword)
        assertEquals("give up", real.lookup("gave up").first().headword)
        // 《老人与海》里 0.3 查不到的词
        for (w in listOf("thole", "oakum", "bitt", "broadbill", "shovelnose", "mustn’t", "You’ll", "am", "were", "gotten", "fishless", "uncramped", "sun-burned", "deep-creased")) {
            assertTrue(w, real.lookup(w).isNotEmpty())
        }
    }
}
