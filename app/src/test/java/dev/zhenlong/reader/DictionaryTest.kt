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

class DictionaryTest {

    /** 和 tools/build_dict.py 的 write() 同一个格式。 */
    private fun dict(vararg entries: Pair<String, String>): DictFile {
        val items = entries.map { it.first.encodeToByteArray() to it.second.encodeToByteArray() }
            .sortedWith { a, b -> java.util.Arrays.compareUnsigned(a.first, b.first) }
        val body = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()
        for ((k, v) in items) {
            offsets += body.size()
            body.write(k); body.write(0); body.write(v)
        }
        offsets += body.size()
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            write("SCD1".toByteArray())
            writeInt(items.size)
            offsets.forEach(::writeInt)
            write(body.toByteArray())
        }
        return DictFile(ByteBuffer.wrap(out.toByteArray()))
    }

    private val hanzi = dict(
        "乐" to "#lè\n快活\n喜欢\n#yuè\n音乐",
        "樂" to "=乐",
        "中" to "#zhōng\n里，内",
        "𠀀" to "#qiū\n古同「丘」",   // 扩展 B 区：UTF-8 4 字节，码点序 ≠ UTF-16 序
        "丘" to "#qiū\n小土山",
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
    )
    private val lookup = Lookup(hanzi, english)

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
        assertEquals(listOf("快活", "喜欢"), r[0].readings[0].senses)

        val t = lookup.lookup("「樂」").single()
        assertEquals("乐", t.headword)
        assertEquals("樂", t.via)
        assertEquals("小土山", lookup.lookup("丘").single().readings.single().senses.single())
        assertEquals("qiū", lookup.lookup("𠀀").single().readings.single().pron)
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
        assertFalse(Lookup.canLookUp("two words"))
        assertFalse(Lookup.canLookUp("123"))
        assertFalse(Lookup.canLookUp("，"))
        assertFalse(Lookup.canLookUp("中华人民共和国成立了"))
    }

    /** 真词典的抽查：没生成 assets/dict 时跳过。 */
    @Test
    fun builtInDictionaries() {
        val dir = File("src/main/assets/dict")
        if (!File(dir, "hanzi.dict").exists()) return
        fun load(name: String) = DictFile(ByteBuffer.wrap(File(dir, name).readBytes()))
        val real = Lookup(load("hanzi.dict"), load("english.dict"))
        assertTrue(real.lookup("的").single().readings.size >= 2)
        assertEquals("乐", real.lookup("樂").single().headword)
        assertEquals("go", real.lookup("went").first().headword)
        assertEquals(listOf("children", "child"), real.lookup("children").map { it.headword })
    }
}
