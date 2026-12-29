package dev.zhenlong.reader.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 文字书排版，全局生效（SPEC §5.4）。除字体外都是滑块上的档位。 */
data class ReaderStyle(
    /** 字号也是中文书 / 西文书各一档（用户 2026-12-21，同字体），用 [fontSizeStepFor] 取。 */
    val fontSizeStep: Int = DEFAULT_FONT_STEP,
    val latinFontSizeStep: Int = DEFAULT_FONT_STEP,
    /**
     * 字体文件夹里的文件名；null = 系统字体（只作兜底，面板里不再列出，用户 2026-12-15）。
     * 中文书 / 西文书各记一个（[fontFor]），读英文书不受中文字体影响，反之亦然。
     */
    val cjkFont: String? = null,
    val latinFont: String? = null,
    val fontWeightStep: Int = 0,
    val lineHeightStep: Int = DEFAULT_LINE_STEP,
    val marginStep: Int = DEFAULT_MARGIN_STEP,
    val verticalMarginStep: Int = DEFAULT_VERTICAL_MARGIN_STEP,
    /** 页眉的章名、页脚的时间和页码（用户 2026-12-15：可以关掉，更沉浸；12-29 起连页眉一起关）。只是不画，版心不变、不重排。 */
    val showHeaderFooter: Boolean = true,
) {
    fun fontFor(cjkBook: Boolean): String? = if (cjkBook) cjkFont else latinFont
    fun withFont(cjkBook: Boolean, fileName: String?) = if (cjkBook) copy(cjkFont = fileName) else copy(latinFont = fileName)

    fun fontSizeStepFor(cjkBook: Boolean): Int = if (cjkBook) fontSizeStep else latinFontSizeStep
    fun withFontSizeStep(cjkBook: Boolean, step: Int) = if (cjkBook) copy(fontSizeStep = step) else copy(latinFontSizeStep = step)
    fun fontScaleFor(cjkBook: Boolean): Double = FONT_SCALES[fontSizeStepFor(cjkBook)]
    val lineHeight: Double get() = LINE_MIN + lineHeightStep * LINE_STEP_SIZE

    /** 加粗：每一笔加宽多少（em）。0 = 字体原样。 */
    val emboldenEm: Float get() = fontWeightStep * WEIGHT_STEP_EM

    /** Readium 的 pageMargins 倍数（左右边距）。 */
    val pageMargins: Double get() = marginStep * MARGIN_STEP_SIZE

    /** 正文距屏幕上缘的留白，dp。 */
    val verticalMarginDp: Int get() = verticalMarginStep * VERTICAL_MARGIN_STEP_DP

    companion object {
        private val FONT_SCALES = doubleArrayOf(0.8, 0.9, 1.0, 1.1, 1.2, 1.3, 1.4, 1.5, 1.65, 1.8, 2.0, 2.2)
        val FONT_STEPS = FONT_SCALES.size
        const val DEFAULT_FONT_STEP = 2        // 1.0

        // 描边加粗：中文常规体的竖笔约 0.06em、粗体约 0.11em，所以 0.01em 一档、最高 0.06em ≈ 粗体
        const val WEIGHT_STEP_EM = 0.01f
        const val WEIGHT_STEPS = 7             // 0 … 0.06em

        const val LINE_MIN = 1.0
        const val LINE_STEP_SIZE = 0.1
        const val LINE_STEPS = 13              // 1.0 … 2.2
        const val DEFAULT_LINE_STEP = 5        // 1.5

        const val MARGIN_STEP_SIZE = 0.25
        const val MARGIN_STEPS = 13            // 0 … 3.0；0 给漫画用，图片铺满
        const val DEFAULT_MARGIN_STEP = 4      // 1.0

        const val VERTICAL_MARGIN_STEP_DP = 8
        const val VERTICAL_MARGIN_STEPS = 9    // 0 … 64dp
        const val DEFAULT_VERTICAL_MARGIN_STEP = 3   // 24dp

        /** 漫画模式的默认：四边不留白，尽量多显示图。 */
        val MANGA_DEFAULT = ReaderStyle(marginStep = 0, verticalMarginStep = 0)
    }
}

data class Settings(
    val libraryRootUri: String? = null,
    val fontsFolderUri: String? = null,
    val readerStyle: ReaderStyle = ReaderStyle(),                 // 文字模式
    val mangaStyle: ReaderStyle = ReaderStyle.MANGA_DEFAULT,      // 漫画模式，各存各的
) {
    fun styleFor(kind: BookKind) = if (kind == BookKind.MANGA) mangaStyle else readerStyle
}

private val Context.dataStore by preferencesDataStore("settings")

class Prefs(private val context: Context) {
    private val libraryRootUri = stringPreferencesKey("libraryRootUri")
    private val fontsFolderUri = stringPreferencesKey("fontsFolderUri")

    /** 一套排版的键；漫画模式的键带 `manga.` 前缀。 */
    private class StyleKeys(prefix: String) {
        val fontSizeStep = intPreferencesKey("${prefix}fontSizeStep")   // 中文书的字号（沿用旧键）
        val latinFontSizeStep = intPreferencesKey("${prefix}latinFontSizeStep")
        val fontFamily = stringPreferencesKey("${prefix}fontFamily")
        val customFont = stringPreferencesKey("${prefix}customFont")   // 中文书的字体（沿用旧键）
        val latinFont = stringPreferencesKey("${prefix}latinFont")
        val fontWeightStep = intPreferencesKey("${prefix}fontWeightStep")
        val lineHeightStep = intPreferencesKey("${prefix}lineHeightStep")
        val hMarginStep = intPreferencesKey("${prefix}hMarginStep")
        val verticalMarginStep = intPreferencesKey("${prefix}verticalMarginStep")
        val showHeaderFooter = booleanPreferencesKey("${prefix}showFooter")   // 旧键：原来只管页脚
    }

    private val textKeys = StyleKeys("")
    private val mangaKeys = StyleKeys("manga.")

    // 旧键：档位 n 表示 0.25 + 0.25n，新键从 0 起，读旧值时 +1
    private val legacyMarginStep = intPreferencesKey("marginStep")

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            libraryRootUri = p[libraryRootUri],
            fontsFolderUri = p[fontsFolderUri],
            readerStyle = p.style(textKeys, ReaderStyle(), legacyMargin = p[legacyMarginStep]?.plus(1)),
            mangaStyle = p.style(mangaKeys, ReaderStyle.MANGA_DEFAULT),
        )
    }

    private fun Preferences.style(k: StyleKeys, d: ReaderStyle, legacyMargin: Int? = null) = ReaderStyle(
        fontSizeStep = (this[k.fontSizeStep] ?: d.fontSizeStep).coerceIn(0, ReaderStyle.FONT_STEPS - 1),
        // 分开之前只有一个字号：西文书没存过就沿用它，升级后字号不变
        latinFontSizeStep = (this[k.latinFontSizeStep] ?: this[k.fontSizeStep] ?: d.latinFontSizeStep).coerceIn(0, ReaderStyle.FONT_STEPS - 1),
        // 旧版存过 fontFamily = SYSTEM 时 customFont 不算数
        cjkFont = this[k.customFont]?.takeIf { this[k.fontFamily] != "SYSTEM" },
        latinFont = this[k.latinFont],
        fontWeightStep = (this[k.fontWeightStep] ?: d.fontWeightStep).coerceIn(0, ReaderStyle.WEIGHT_STEPS - 1),
        lineHeightStep = (this[k.lineHeightStep] ?: d.lineHeightStep).coerceIn(0, ReaderStyle.LINE_STEPS - 1),
        marginStep = (this[k.hMarginStep] ?: legacyMargin ?: d.marginStep).coerceIn(0, ReaderStyle.MARGIN_STEPS - 1),
        verticalMarginStep = (this[k.verticalMarginStep] ?: d.verticalMarginStep).coerceIn(0, ReaderStyle.VERTICAL_MARGIN_STEPS - 1),
        showHeaderFooter = this[k.showHeaderFooter] ?: d.showHeaderFooter,
    )

    suspend fun setLibraryRootUri(uri: String) = context.dataStore.edit { it[libraryRootUri] = uri }

    suspend fun setFontsFolderUri(uri: String) = context.dataStore.edit { it[fontsFolderUri] = uri }

    suspend fun setReaderStyle(kind: BookKind, style: ReaderStyle) = context.dataStore.edit {
        val k = if (kind == BookKind.MANGA) mangaKeys else textKeys
        it[k.fontSizeStep] = style.fontSizeStep
        it[k.latinFontSizeStep] = style.latinFontSizeStep
        it.remove(k.fontFamily)
        it[k.fontWeightStep] = style.fontWeightStep
        it[k.lineHeightStep] = style.lineHeightStep
        it[k.hMarginStep] = style.marginStep
        it[k.verticalMarginStep] = style.verticalMarginStep
        it[k.showHeaderFooter] = style.showHeaderFooter
        style.cjkFont?.let { name -> it[k.customFont] = name } ?: it.remove(k.customFont)
        style.latinFont?.let { name -> it[k.latinFont] = name } ?: it.remove(k.latinFont)
    }
}
