package dev.zhenlong.reader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.zhenlong.reader.data.ShelfItem
import kotlin.math.roundToInt

/** 书架长按菜单的一项。 */
internal class ShelfAction(val label: String, val run: () -> Unit)

/** 长按的是哪本，和它在书架上占的位置（[bounds]：封面的左右上沿，下沿含搁板和书名）。 */
internal class ShelfMenuTarget(val item: ShelfItem, val bounds: Rect)

private val MenuRowHeight = 52.dp       // 和颜色条同高
private val MenuPadding = 6.dp
private val MenuItemPadding = 16.dp
private val ConfirmWidth = 280.dp
private val ConfirmRoom = 184.dp        // 确认那一步大约多高：按它决定放上面还是下面，点「删除」后小窗不会换边

/**
 * 长按封面弹出的菜单（用户 2026-12-29，取代 12-05 从屏幕底部升起的整宽板子）：贴着那本书的一条小窗，尖角指着它，
 * 和颜色条、查词小窗是一家（见 Bubble.kt）。横排一行字，差不多正好落在两行书之间；尖角已经说明是哪本，不再写书名。
 * 放在书的下方，底下放不开就放上方。点外面或返回键关掉。
 * 「删除」会真的删文件，先在原处换成一句确认（写明书名），不另弹窗。
 */
@Composable
internal fun ShelfItemMenu(
    target: ShelfMenuTarget,
    actions: List<ShelfAction>,
    onDelete: (onResult: (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val item = target.item
    var confirming by remember(target) { mutableStateOf(false) }
    var failed by remember(target) { mutableStateOf(false) }
    BackHandler { if (confirming && !failed) confirming = false else onDismiss() }

    BoxWithConstraints(Modifier.fillMaxSize().clickable(onClick = onDismiss)) {
        val screenWidth = constraints.maxWidth
        val screenHeight = constraints.maxHeight
        val bounds = target.bounds
        val below = with(LocalDensity.current) {
            val roomBelow = screenHeight - bounds.bottom
            roomBelow >= (TailGap + TailHeight + ConfirmRoom + BubbleEdge).toPx() || roomBelow >= bounds.top
        }
        val shape = remember(target, screenWidth, below) { BubbleShape(bounds.center.x, screenWidth, up = below) }
        Box(
            Modifier
                .layout { measurable, constraints ->
                    val bubble = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        val gap = TailGap.toPx()
                        val y = if (below) bounds.bottom + gap else bounds.top - gap - bubble.height
                        bubble.place(
                            bubbleX(bounds.center.x, bubble.width.toFloat(), screenWidth),
                            y.roundToInt().coerceIn(0, (screenHeight - bubble.height).coerceAtLeast(0)),
                        )
                    }
                }
                .background(Color.White, shape).border(OnePx, Color.Black, shape)
                .pointerInput(Unit) { detectTapGestures() }   // 小窗里的空白处不算「点外面」
                .padding(top = if (below) TailHeight else 0.dp, bottom = if (below) 0.dp else TailHeight),
        ) {
            when {
                failed -> Notice(item.title, "删不掉：在设置里重新选择一次书库文件夹，给书架写入权限") {
                    MenuItem("好", Modifier.weight(1f), onClick = onDismiss)
                }
                confirming -> Notice(
                    item.title,
                    when (item) {
                        is ShelfItem.Single -> "从书库文件夹里删掉这个文件，不能恢复"
                        is ShelfItem.Set -> "从书库文件夹里删掉整个文件夹（${item.count} 本），不能恢复"
                    },
                ) {
                    // 「取消」在右：小窗在书上方时，这一排正好盖在刚点过的「删除」上，手快连点两下落在「取消」
                    MenuItem("删除", Modifier.weight(1f), bold = true) {
                        // 删掉了才关；删不掉留在小窗里说原因
                        onDelete { ok -> if (ok) onDismiss() else failed = true }
                    }
                    MenuItem("取消", Modifier.weight(1f)) { confirming = false }
                }
                else -> Row(Modifier.padding(horizontal = MenuPadding)) {
                    actions.forEach { action ->
                        MenuItem(action.label) {
                            action.run()
                            onDismiss()
                        }
                    }
                    MenuItem("删除") { confirming = true }
                }
            }
        }
    }
}

/** 书名（灰）+ 一句话 + 一排按钮。 */
@Composable
private fun Notice(title: String, text: String, buttons: @Composable RowScope.() -> Unit) {
    Column(Modifier.width(ConfirmWidth).padding(horizontal = MenuPadding)) {
        Column(Modifier.padding(start = MenuItemPadding, end = MenuItemPadding, top = 14.dp)) {
            Text(title, color = SecondaryInk, fontSize = InkType.Caption, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(text, Modifier.padding(top = 6.dp), fontSize = InkType.Control)
        }
        Row(Modifier.fillMaxWidth(), content = buttons)
    }
}

@Composable
private fun MenuItem(label: String, modifier: Modifier = Modifier, bold: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.height(MenuRowHeight).clickable(onClick = onClick).padding(horizontal = MenuItemPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = InkType.Control, fontWeight = if (bold) FontWeight.Bold else null, maxLines = 1)
    }
}
