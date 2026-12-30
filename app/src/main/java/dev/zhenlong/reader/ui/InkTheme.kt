package dev.zhenlong.reader.ui

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import dev.zhenlong.reader.R

/**
 * 除了阅读统计页，全 app 只有黑、白和这两档灰（16 级灰下都分得清）：
 * [SecondaryInk] 说明 / 标签文字，让位给正文和封面；[EdgeGray] 描边、细轨、分隔线——比黑轻、比 #CCC 看得见（彩膜上浅灰就是白）。
 */
internal val SecondaryInk = Color(0xFF5A5A5A)
internal val EdgeGray = Color(0xFF999999)

/**
 * 阅读统计是全 app 唯一用颜色说话的页面（用户 2026-12-30：彩墨屏不用那么单调），一个蓝色说时长、一个橙色点出最久的那根：
 * [HeatLevels] 热力图 1–4 档（0 档 = 白底 + [EdgeGray] 细边），同一个蓝由浅到深；最浅一档对白底也有 2:1，再浅彩膜上就是白。
 * 彩膜会把颜色压淡一半左右，所以都取得比想要的观感浓。
 */
internal val StatsBlue = Color(0xFF1F85DE)
internal val StatsOrange = Color(0xFFF08A24)
/** 书单里垫在字下面的横条：要压得住黑字，又不能淡到看不见。 */
internal val StatsTint = Color(0xFFB5DAF7)
internal val HeatLevels = listOf(Color.White, Color(0xFF82BCEB), Color(0xFF4A9FE0), Color(0xFF1F78C8), Color(0xFF0B4585))

/** 书签红：书架上置顶的书签带（用户 2026-12-28），和「现在在第几屏」的圆点。[RibbonFold] = 带子搭过板沿的折痕。 */
internal val RibbonRed = Color(0xFFA8321F)
internal val RibbonFold = Color(0xFF6E1F13)

/**
 * 搁板的木色（2026-12-30）：台面、板沿、板底的深边、书投在台面上的影子，四块平涂。
 * 系统上屏会压一条 γ1.42，这里的值是按压完正好落在面板 16 级灰阶上反推的（台面 → #DDBB88、板沿 → #AA7744），
 * 不靠抖动凑颜色，大块平涂才干净。
 */
internal val WoodTop = Color(0xFFE7CDA4)
internal val WoodFront = Color(0xFFC09565)
internal val WoodEdge = Color(0xFF76523E)
internal val WoodShade = Color(0xFFC0A075)

private val InkColors = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    secondary = Color.Black,
    onSecondary = Color.White,
    background = Color.White,
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color.White,
    onSurfaceVariant = SecondaryInk,
    outline = EdgeGray,
)

/**
 * 字号阶梯：统计大数 34 / 中数 22 · 页面标题 18 · 书名 / 正文 16 · 控件 15 · 说明 13 · 小字 12 · 页眉页脚 11。
 * 目录项 17sp 是用户 2026-11-03 单独定的，不进阶梯。
 */
internal object InkType {
    val Hero = 34.sp
    val Figure = 22.sp
    val Title = 18.sp
    val Body = 16.sp
    val Control = 15.sp
    val Caption = 13.sp
    val Small = 12.sp
    val PageChrome = 11.sp
}

/** 所有页面顶栏同高：书架的搜索框栏、一套、设置、目录、阅读工具条，切页面时标题基线不跳。 */
internal val TopBarHeight = 56.dp

/** 「← 标题」顶栏：返回图标的字形边缘落在 [ScreenMargin] 上。[trailing] 放右侧的页签 / 切换等。 */
@Composable
internal fun TitleBar(title: String?, onBack: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().height(TopBarHeight).padding(horizontal = ScreenMargin - BarIconInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarIcon(R.drawable.ic_back, "返回", onBack)
        if (title != null) Text(title, Modifier.weight(1f, fill = false), fontSize = InkType.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

/** 按压无任何视觉反馈（SPEC §2.1）。 */
private object NoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = object : Modifier.Node() {}
    override fun equals(other: Any?) = other === this
    override fun hashCode() = -1
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InkTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = InkColors) {
        CompositionLocalProvider(
            LocalIndication provides NoIndication,
            LocalRippleConfiguration provides null,
            content = content,
        )
    }
}

/**
 * 让开系统栏，但按「栏始终在」来算：从阅读器（全屏）退回来时状态栏是稍后才重新出现的，
 * 跟着实际可见性走的话，整页会先顶到屏幕最上面、再被推下来——墨水屏上多一次整屏刷新。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Modifier.stableSystemBarsPadding(): Modifier = windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)

/** 1 物理像素。 */
val OnePx: Dp
    @Composable get() = with(LocalDensity.current) { 1.toDp() }
