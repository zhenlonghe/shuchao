package dev.zhenlong.reader.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/*
 * 浮动小窗一家（用户 2026-12-29 统一）：颜色条、查词 / 脚注小窗、书架长按菜单，都是白底、1px 黑框、[BubbleCorner] 圆角，
 * 不画阴影（墨水屏上是一片脏灰），里面不画分隔线、靠留白分组。指着某样东西的再加一个尖角（[BubbleShape]）。
 */
internal val BubbleCorner = 8.dp
internal val BubbleEdge = 12.dp    // 离屏幕边至少留这么多
internal val TailWidth = 16.dp
internal val TailHeight = 8.dp
internal val TailGap = 4.dp        // 尖角离它指着的东西的距离

/** 小窗左缘的 x：对着 [center] 居中，靠边时收进屏幕里。 */
internal fun Density.bubbleX(center: Float, width: Float, screenWidth: Int): Int {
    val edge = BubbleEdge.toPx()
    return (center - width / 2).coerceIn(edge, (screenWidth - edge - width).coerceAtLeast(edge)).roundToInt()
}

/** 圆角框 + 一个尖角，指着屏幕上 x = [center] 处（小窗自己按 [bubbleX] 摆）；[up] = 尖角朝上（框在所指之物的下方）。尖角占掉小窗上 / 下沿的 [TailHeight]。 */
internal class BubbleShape(private val center: Float, private val screenWidth: Int, private val up: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val h = TailHeight.toPx()
        val half = TailWidth.toPx() / 2
        val reach = BubbleCorner.toPx() + half
        val tail = (center - bubbleX(center, size.width, screenWidth)).coerceIn(reach, (size.width - reach).coerceAtLeast(reach))
        val body = if (up) Rect(0f, h, size.width, size.height) else Rect(0f, 0f, size.width, size.height - h)
        val box = Path().apply { addRoundRect(RoundRect(body, CornerRadius(BubbleCorner.toPx()))) }
        val root = if (up) body.top + 1 else body.bottom - 1   // 伸进框里一点，合并后没有接缝
        val tip = Path().apply {
            moveTo(tail - half, root)
            lineTo(tail, if (up) 0f else size.height)
            lineTo(tail + half, root)
            close()
        }
        Outline.Generic(Path.combine(PathOperation.Union, box, tip))
    }
}
