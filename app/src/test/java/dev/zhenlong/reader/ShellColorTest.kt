package dev.zhenlong.reader

import dev.zhenlong.reader.ui.shellColorOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellColorTest {
    private fun solid(c: Long) = IntArray(100) { c.toInt() }

    @Test
    fun keepsHueAndCapsLight() {
        assertEquals(0xFFAA1109.toInt(), shellColorOf(solid(0xFFC8140A)))        // 只压暗，颜色还是那个颜色
        val white = shellColorOf(solid(0xFFFFFFFF)) and 0xFF
        assertTrue("$white", white in 160..170)                                   // 白封面：压到和书口分得开的灰
        assertEquals(0xFF000000.toInt(), shellColorOf(solid(0xFF000000)))
    }
}
