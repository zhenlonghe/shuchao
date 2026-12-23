package dev.zhenlong.reader

import dev.zhenlong.reader.reader.fontHasCjk
import dev.zhenlong.reader.reader.shortFontName
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

class FontsTest {
    @Test
    fun `中文字体名去掉字符集和版本后缀`() {
        assertEquals("方正屏显雅宋", shortFontName("方正屏显雅宋_GBK"))
        assertEquals("霞鹜文楷", shortFontName("霞鹜文楷 GB 屏幕阅读版"))
        assertEquals("仓耳今楷05", shortFontName("仓耳今楷05"))
        assertEquals("Source Serif 4", shortFontName("Source Serif 4"))
        assertEquals("My_Font", shortFontName("My_Font"))
    }

    @Test
    fun `按 cmap 认出有没有汉字`() {
        assertEquals(false, hasCjk(format4(0x20, 0x7E)))
        assertEquals(true, hasCjk(format4(0x4E00, 0x9FA5)))
        assertEquals(false, hasCjk(format12(0x20, 0x24F)))
        assertEquals(true, hasCjk(format12(0x4E00, 0x9FA5)))
    }

    private fun format4(start: Int, end: Int) = ByteBuffer.allocate(32).apply {
        shorts(4, 32, 0, 4, 0, 0, 0, end, 0xFFFF, 0, start, 0xFFFF, 1, 1, 0, 0)
    }.array()

    private fun format12(start: Int, end: Int) = ByteBuffer.allocate(28).apply {
        shorts(12, 0)
        putInt(28).putInt(0).putInt(1).putInt(start).putInt(end).putInt(1)
    }.array()

    private fun ByteBuffer.shorts(vararg v: Int) = v.forEach { putShort(it.toShort()) }

    /** 只有一张 cmap 表的字体文件。 */
    private fun hasCjk(subtable: ByteArray): Boolean? {
        val font = ByteBuffer.allocate(28 + 12 + subtable.size).apply {
            putInt(0x00010000)
            shorts(1, 0, 0, 0)
            putInt(0x636D6170).putInt(0).putInt(28).putInt(12 + subtable.size)
            shorts(0, 1, 3, 1)
            putInt(12).put(subtable)
        }
        val file = File.createTempFile("font", ".ttf").apply { writeBytes(font.array()); deleteOnExit() }
        return FileChannel.open(file.toPath(), StandardOpenOption.READ).use(::fontHasCjk)
    }
}
