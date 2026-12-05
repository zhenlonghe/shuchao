package dev.zhenlong.reader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.zhenlong.reader.data.ShelfItem

/** 书架长按菜单的一项。 */
internal class ShelfAction(val label: String, val run: () -> Unit)

private val MenuRowHeight = 52.dp
private val MenuHeaderHeight = 44.dp

/**
 * 长按封面弹出的菜单（用户 2026-12-05）：从屏幕底部升起的一块白板，上沿一道描边灰细线和书架分开（同阅读工具条的面板），
 * 不铺半透明遮罩（SPEC §2.2）；点菜单外面或返回键关掉。
 * 「删除」会真的删文件，先在同一块板子里换成一句确认，不另弹窗。
 */
@Composable
internal fun ShelfItemMenu(
    item: ShelfItem,
    actions: List<ShelfAction>,
    onDelete: (onResult: (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    var confirming by remember(item.key) { mutableStateOf(false) }
    var failed by remember(item.key) { mutableStateOf(false) }
    BackHandler { if (confirming) confirming = false else onDismiss() }

    Box(Modifier.fillMaxSize().clickable(onClick = onDismiss)) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.White)
                .pointerInput(Unit) { detectTapGestures() },   // 板子上的空白处不算「点外面」
        ) {
            Box(Modifier.fillMaxWidth().height(OnePx).background(EdgeGray))
            val header = when {
                failed -> "删不掉：在设置里重新选择一次书库文件夹，给书架写入权限"
                confirming -> when (item) {
                    is ShelfItem.Single -> "从书库文件夹里删掉这个文件，不能恢复"
                    is ShelfItem.Set -> "从书库文件夹里删掉整个文件夹（${item.count} 本），不能恢复"
                }
                else -> null
            }
            Box(Modifier.fillMaxWidth().height(MenuHeaderHeight).padding(horizontal = ScreenMargin), contentAlignment = Alignment.CenterStart) {
                Text(item.title, color = SecondaryInk, fontSize = InkType.Caption, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            if (header != null) {
                Text(header, Modifier.padding(horizontal = ScreenMargin).padding(bottom = 8.dp), fontSize = InkType.Body)
            }
            when {
                failed -> MenuRow("好", onClick = onDismiss)
                confirming -> Row(Modifier.fillMaxWidth()) {
                    MenuRow("取消", Modifier.weight(1f)) { confirming = false }
                    MenuRow("删除", Modifier.weight(1f), bold = true) {
                        // 删掉了才关；删不掉留在板子上说原因
                        onDelete { ok -> if (ok) onDismiss() else failed = true }
                    }
                }
                else -> {
                    actions.forEach { action ->
                        MenuRow(action.label) {
                            action.run()
                            onDismiss()
                        }
                    }
                    MenuRow("删除") { confirming = true }
                }
            }
            Box(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun MenuRow(label: String, modifier: Modifier = Modifier.fillMaxWidth(), bold: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.height(MenuRowHeight).clickable(onClick = onClick).padding(horizontal = ScreenMargin),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(label, fontSize = InkType.Body, fontWeight = if (bold) FontWeight.Bold else null)
    }
}
