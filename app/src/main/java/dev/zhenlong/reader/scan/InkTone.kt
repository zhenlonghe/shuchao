package dev.zhenlong.reader.scan

import android.graphics.Bitmap
import java.util.stream.IntStream
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 彩色图按彩膜补一补，封面（[LibraryScanner]）和书里的彩图用同一套参数。
 * 这台设备的系统把送上屏的每个通道都压一条约 γ1.42 的曲线（2026-12-30 截图量的：#1F85DE → #0D65D1、#B5DAF7 → #9CCCF4），彩膜再吃掉一层亮度，
 * 所以抬中间调（γ[GAMMA]，黑还是黑、白还是白）、饱和度略加。黑白图不碰：线条和网点本来就是按黑白印的，抬了只会发灰。
 */
internal object InkTone {
    const val GAMMA = 0.85f
    const val SATURATION = 1.25f
    val GAMMA_LUT = IntArray(256) { ((it / 255f).pow(GAMMA) * 255f).roundToInt() }

    /** 彩图原地补色，黑白图原样返回。[bitmap] 要是可写的。耗时，别在主线程调。 */
    fun apply(bitmap: Bitmap): Bitmap {
        if (!bitmap.isMutable || !isColor(bitmap)) return bitmap
        val w = bitmap.width
        val strips = (bitmap.height + STRIP_ROWS - 1) / STRIP_ROWS
        // 分条并行（四个小核）：一整页六百万像素单线程要两三百毫秒，直接加在第一页出图的时间上
        IntStream.range(0, strips).parallel().forEach { s ->
            val y = s * STRIP_ROWS
            val rows = minOf(STRIP_ROWS, bitmap.height - y)
            val px = IntArray(w * rows)
            bitmap.getPixels(px, 0, w, 0, y, w, rows)
            for (i in px.indices) px[i] = tone(px[i])
            bitmap.setPixels(px, 0, w, 0, y, w, rows)
        }
        return bitmap
    }

    private fun isColor(bitmap: Bitmap): Boolean {
        val cols = minOf(SAMPLES, bitmap.width)
        val rows = minOf(SAMPLES, bitmap.height)
        val line = IntArray(bitmap.width)
        val sampled = IntArray(cols * rows)
        for (r in 0 until rows) {
            bitmap.getPixels(line, 0, bitmap.width, 0, r * bitmap.height / rows, bitmap.width, 1)
            for (c in 0 until cols) sampled[r * cols + c] = line[c * bitmap.width / cols]
        }
        return isColor(sampled)
    }

    /**
     * 有颜色的像素够不够多。真机书库抽查 6 本：黑白漫画页的色差全是 0，彩页最少也有 4% 的像素色差超过 48；
     * 发黄的扫描页整页偏色，但色差只有二三十，不算彩图。
     */
    fun isColor(pixels: IntArray): Boolean {
        val colored = pixels.count { p ->
            val r = p shr 16 and 0xFF
            val g = p shr 8 and 0xFF
            val b = p and 0xFF
            maxOf(r, g, b) - minOf(r, g, b) > COLOR_CHROMA
        }
        return colored * 100 >= pixels.size * COLOR_PERCENT
    }

    /** 一个像素：先加饱和度（同 ColorMatrix.setSaturation 的权重），再套 γ；透明度不动。 */
    fun tone(p: Int): Int {
        val r = p shr 16 and 0xFF
        val g = p shr 8 and 0xFF
        val b = p and 0xFF
        // 定点：(1 − s) × 亮度，和 s × 通道，都放大 1024 倍
        val gray = -((r * 213 + g * 715 + b * 72) * 256 / 1000)
        fun channel(v: Int) = GAMMA_LUT[((v * 1280 + gray + 512) shr 10).coerceIn(0, 255)]
        return (p and 0xFF000000.toInt()) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    private const val STRIP_ROWS = 64
    private const val SAMPLES = 64
    private const val COLOR_CHROMA = 48
    private const val COLOR_PERCENT = 2
}
