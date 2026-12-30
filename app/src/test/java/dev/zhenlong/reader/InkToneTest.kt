package dev.zhenlong.reader

import dev.zhenlong.reader.scan.InkTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InkToneTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun blackAndWhiteStayPut() {
        assertEquals(rgb(0, 0, 0), InkTone.tone(rgb(0, 0, 0)))
        assertEquals(rgb(255, 255, 255), InkTone.tone(rgb(255, 255, 255)))
        assertEquals(0x00FFFFFF, InkTone.tone(0x00FFFFFF))   // 透明度不动
    }

    @Test
    fun graysLiftEvenlyAndColorsSaturate() {
        for (v in 1..254) {
            val p = InkTone.tone(rgb(v, v, v))
            assertEquals(p shr 16 and 0xFF, p and 0xFF)
            assertTrue((p and 0xFF) >= v)
        }
        val p = InkTone.tone(rgb(200, 100, 80))
        assertTrue((p shr 16 and 0xFF) - (p and 0xFF) > 200 - 80)
    }

    @Test
    fun onlyRealColorCounts() {
        val gray = IntArray(1000) { rgb(it % 256, it % 256, it % 256) }
        assertFalse(InkTone.isColor(gray))
        assertFalse(InkTone.isColor(IntArray(1000) { rgb(240, 230, 210) }))   // 发黄的扫描页
        assertTrue(InkTone.isColor(gray.copyOf().also { for (i in 0 until 40) it[i] = rgb(220, 60, 40) }))
    }
}
