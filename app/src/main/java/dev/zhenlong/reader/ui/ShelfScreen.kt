package dev.zhenlong.reader.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.util.DisplayMetrics
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.rememberAsyncImagePainter
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Size as CoilSize
import dev.zhenlong.reader.R
import dev.zhenlong.reader.data.Book
import dev.zhenlong.reader.data.ShelfItem
import dev.zhenlong.reader.data.ReadState
import dev.zhenlong.reader.data.arrangeByRecent
import dev.zhenlong.reader.data.shelfProgress
import dev.zhenlong.reader.scan.ScanState
import java.io.File
import kotlin.math.roundToInt

private const val COLUMNS = 3
private const val MAX_ROWS = 3
internal const val SHELF_PAGE_ITEMS = COLUMNS * MAX_ROWS
private val BarHeight = 48.dp
// 全屏共用的左右边距：封面外缘、顶栏图标的字形边缘都落在这条线上
internal val ScreenMargin = 24.dp
// 书宽占一列（板宽 / 3）的比例：三行的高度把书宽限在这么大，多出来的宽度全进列间，书两两之间约半本书宽
private const val COVER_OF_COLUMN = 0.64f
private val MinCoverWidth = 80.dp     // 键盘弹出等矮窗口下，宁可少放一行也不把封面压到看不清
// 搁板（用户 2026-12-26，参考实体书架；2026-12-30 上木色）：和搜索框同宽，露一点台面、一道板沿，书立在台面中间。画法见 [board]
private val BoardBehind = 4.dp         // 台面在书脚后面露出的进深（被书挡住）
private val BoardFront = 3.dp          // 台面在书脚前面的进深
private val BoardLip = 6.dp            // 板沿的厚度：彩色至少要 3–4dp 宽才成色块，也才像一块托得住书的板
private val ShadeWidth = 5.dp          // 书投在右边台面上的影子
private val BoardTaper = 5.dp          // 台面后缘两端各收进这么多：近大远小
private val BoardHeight = BoardFront + BoardLip   // 书脚以下占的高度
// 书的厚度（用户 2026-12-26）：封面左缘一道书脊压痕，右边露出书口的几层页边。画法见 [bookBody]
private val SpineCrease = 3.5.dp
private val PageEdgePitch = 1.6.dp     // 页边线的间距；最外一层是封底
private const val PAGE_EDGES = 2
// 一套（用户 2026-12-29，取代封面右上角的册数角标）：第一卷后面露出后几卷的书壳边，一卷比一卷往右错、矮一截。画法见 [volumesBehind]
private const val MAX_BEHIND = 2       // 最多露两卷；只有两卷的套就露一卷
private val VolumeShift = 4.dp
private val VolumeDrop = 4.dp
// 置顶的书签带：从书脚垂下，长度从书脚算起（含搁板）。画法见 [ribbon]
private val RibbonWidth = 8.dp
private val RibbonLength = 23.dp
private val RibbonNotch = 3.dp
private val RibbonEnd = 16.dp          // 离封面右缘
private val BoardToTitle = 8.dp        // 只有套内 / 搜索写书名；主书架板下什么都没有（用户 2026-12-26：只看封面，书名和进度都不要）
private val MinRowGap = 8.dp          // 行间（以及网格上下）留白的下限；通常远大于此，见 PagedGrid
private val MinBottomGap = 28.dp      // 最后一行下面放页码圆点（[PageDots]）：再矮就压到书名上了
private val TitleLine = 19.sp         // 行高用 sp：跟随系统字号，说明文字不会被固定 dp 裁掉
private val CaptionGray = SecondaryInk   // 说明文字压淡一档：封面是主角，黑字会和封面抢眼
// 封面描边用 EdgeGray（对照微信读书：封面是浅灰细边，不是黑框）
/**
 * 封面按原书比例（高 / 宽）立在搁板上：同宽、高低错落、不裁字。只有超出这个范围的（瘦长的漫画、横幅扫描图）才居中裁到边界。
 * 上限也是每格留的高度：再高，三行之间就没有留白了。
 */
const val MIN_COVER_RATIO = 1.2f
const val MAX_COVER_RATIO = 1.5f
private const val BLANK_COVER_RATIO = 1.45f   // 没有封面的书：常见开本

// 封面小圆角（用户 2026-12-09）：呼应墨案屏幕窗口的圆角，再大就像 App 图标、不像一本书。下面两角是直的：书立在搁板上，圆角会漏出两个白缺口
private val CoverCorner = 4.dp
private val CoverShape = RoundedCornerShape(topStart = CoverCorner, topEnd = CoverCorner)

/**
 * 书架封面的像素宽度（竖屏、三行都放得下时），高度随原书比例（[MIN_COVER_RATIO]–[MAX_COVER_RATIO]）。
 * 扫描器按这个宽度生成缩略图，书架上 1:1 贴图，不再二次缩放。和 [PagedGrid] 的算法保持一致。
 */
fun shelfCoverWidthPx(metrics: DisplayMetrics): Int =
    ((metrics.widthPixels / metrics.density - ScreenMargin.value * 2) / COLUMNS * COVER_OF_COLUMN * metrics.density).roundToInt()

@Composable
fun ShelfScreen(
    onOpenBook: (Book) -> Unit,
    onOpenStats: () -> Unit,
    vm: ShelfViewModel = viewModel(),
) {
    val ui = vm.ui.collectAsStateWithLifecycle().value
    val freshReads = vm.reads.collectAsStateWithLifecycle().value
    // logcat「Fully drawn」= 冷启动到书架内容出现的耗时（SPEC §9）
    ReportDrawnWhen { ui != null }
    // 书库还没备好：连白底都不画（窗口是透明的，见 themes.xml），不给墨水屏一次空白刷新
    if (ui == null) return
    val reads: Map<String, ReadState> = freshReads ?: ui.reads
    // 顶层书架（含刚点开搜索、还没输字时）按最近阅读 / 新加入排；套内按卷序，搜索结果按书名
    val topLevel = ui.seriesName == null && ui.query.isNullOrBlank()
    val items = if (topLevel) remember(ui.items, reads, ui.pinned) { arrangeByRecent(ui.items, reads, ui.pinned) } else ui.items
    val exportBlocked = vm.exportBlocked.collectAsStateWithLifecycle().value
    val context = LocalContext.current
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setLibraryRoot(uri)
    }
    val pickFolder = { folderPicker.launchOrToast(context, LIBRARY_FOLDER) }
    // 菜单贴着长按的那本书：书架内容一变（扫描完重排、翻屏）位置就不对了，跟着收起
    var menuFor by remember(items, ui.page) { mutableStateOf<ShelfMenuTarget?>(null) }
    val screen = remember { CoordinatesHolder() }
    val scan = ui.scan
    val message: Pair<String, (() -> Unit)?>? = when {
        // 已经有书时扫描（下拉刷新）不换掉书架，只在搜索框里写一句：整屏换成提示再换回来，墨水屏要多刷两次
        scan is ScanState.Running && items.isEmpty() && ui.query.isNullOrBlank() -> (if (scan.total > 0) "正在扫描 ${scan.done}/${scan.total}" else "正在扫描") to null
        !ui.hasLibraryRoot -> "选择书库文件夹" to pickFolder
        scan is ScanState.Failed && items.isEmpty() -> "${scan.message}，点这里重新选择" to pickFolder
        items.isEmpty() -> (if (ui.query.isNullOrBlank()) "书库里没有 EPUB" else "没有匹配的书") to null
        else -> null
    }
    // 主书架默认只有书（用户 2026-12-26，取代 11-03 的常驻）：下拉才露出搜索框（右端是阅读统计），上滑 / 翻屏 / 返回键收起。
    // 露出来以后再下拉 = 刷新书架（用户 2026-12-28，取代每次回到书架自动扫一遍）。
    // 出了提示语（没选书库、没有书）时一直在
    val home = ui.seriesName == null && ui.query == null
    var barShown by remember { mutableStateOf(false) }

    // 有提示语时搜索框常驻，返回键收不起它：不拦，否则白白吞掉一次
    BackHandler(enabled = !home || (barShown && message == null)) {
        when {
            ui.query != null -> vm.closeSearch()
            ui.seriesName != null -> vm.closeSeries()
            else -> barShown = false
        }
    }

    // 平时用不到选文件夹（用户 2026-12-30 去掉了设置页）；只有授权失效 / 写不进去时，提示写在搜索框里，点提示重选
    val folderProblem = when {
        message != null -> null
        scan is ScanState.Failed -> "${scan.message}，点这里重新选择"
        exportBlocked -> "划线写不进书库，点这里重新选择文件夹"
        else -> null
    }
    val searchPill = @Composable {
        SearchPill(
            hint = when {
                message != null -> ""
                scan is ScanState.Running -> "正在刷新书架…"   // 不写进度数字：每变一次就局刷一次
                else -> folderProblem.orEmpty()
            },
            onHint = pickFolder.takeIf { folderProblem != null && scan !is ScanState.Running },
            onSearch = { barShown = false; vm.startSearch() },
            onStats = onOpenStats,
        )
    }
    Box(
        Modifier.fillMaxSize().background(Color.White).stableSystemBarsPadding().imePadding()
            .onPlaced { screen.value = it }
            .onSizeChanged { menuFor = null },   // 键盘起落：网格重排，菜单同样收起
    ) {
        Column(Modifier.fillMaxSize()) {
            when {
                ui.query != null -> SearchBar(initial = ui.query, onQuery = vm::setQuery, onClose = vm::closeSearch)
                ui.seriesName != null -> SeriesBar(ui.seriesName, items.size, onBack = vm::closeSeries)
                message != null -> searchPill()
            }
            // 上下滑只管搜索框和刷新，在哪一屏、从哪里起手（包括搜索框上）都行；左右滑翻屏在 PagedGrid 里
            val barVisible = barShown || message != null
            Box(
                Modifier.fillMaxSize().verticalPageSwipe(home, barVisible) { turn ->
                    when {
                        !home -> Unit
                        turn > 0 -> barShown = false
                        barVisible -> vm.rescan()
                        else -> barShown = true
                    }
                },
            ) {
                if (message != null) {
                    CenterText(message.first, message.second)
                } else {
                    PagedGrid(
                        items = items,
                        // 置顶标记只在顶层画：顶层的顺序才受置顶影响
                        isPinned = { home && it.key in ui.pinned },
                        // 主书架给搜索框留出它的位置：露出来时书一动不动，只局刷那一条
                        headroom = if (home) ShelfBarHeight + BarBelowPill else null,
                        // 主书架只有封面和搁板；套内（区别只在「卷01」）和搜索（要看哪个字匹配上）写书名
                        showTitles = !home,
                        // 进度不画出来，只给读屏念
                        progressOf = { item -> if (home) shelfProgress(item, reads) else null },
                        page = ui.page,
                        onPage = { barShown = false; vm.setPage(it) },
                        onClick = { item ->
                            when (item) {
                                is ShelfItem.Single -> onOpenBook(item.book)
                                is ShelfItem.Set -> { barShown = false; vm.openSeries(item.series.id) }
                            }
                        },
                        onLongClick = { item, cover, cell ->
                            screen.value?.takeIf { it.isAttached }?.let { root ->
                                val foot = root.localBoundingBoxOf(cell, clipBounds = false).bottom
                                menuFor = ShelfMenuTarget(item, root.localBoundingBoxOf(cover, clipBounds = false).copy(bottom = foot))
                            }
                        },
                    )
                    if (home && barShown) searchPill()
                }
            }
        }
        menuFor?.let { target ->
            val item = target.item
            // 顶层：置顶 / 移出；套内：移出这一卷；搜索：结果里也有不在书架上的书，按它现在的状态给「加入」或「移出」
            val actions = buildList {
                if (home) {
                    val pinned = item.key in ui.pinned
                    add(ShelfAction(if (pinned) "取消置顶" else "置顶") { vm.setPinned(item, !pinned) })
                }
                val hidden = ui.isHidden(item)
                add(ShelfAction(if (hidden) "加入书架" else "移出书架") { vm.setOnShelf(item, hidden) })
            }
            ShelfItemMenu(target, actions, onDelete = { onResult -> vm.delete(item, onResult) }, onDismiss = { menuFor = null })
        }
    }
}

/**
 * 顶层书架的搜索框（用户 2026-11-03，参考微信读书）：圆角胶囊，左 🔍、最右阅读统计（用户 2026-12-30，原为设置齿轮），不写提示语、不画竖线（用户 2026-11-03：都知道怎么搜）。点框 = 进搜索。
 * 平时收着，下拉才出现（用户 2026-12-26）。[hint]：正在刷新 / 书库文件夹出问题时写一句；[onHint] 非 null = 点这句话做别的事，不进搜索（🔍 照常）。
 */
@Composable
private fun SearchPill(hint: String, onHint: (() -> Unit)?, onSearch: () -> Unit, onStats: () -> Unit) {
    PillRow {
        Row(Modifier.weight(1f).fillMaxHeight().clickable(onClick = onSearch), verticalAlignment = Alignment.CenterVertically) {
            PillSearchIcon()
            Box(
                Modifier.weight(1f).fillMaxHeight().then(if (onHint != null) Modifier.clickable(onClick = onHint) else Modifier),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(hint, color = CaptionGray, fontSize = InkType.Control, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        PillIcon(R.drawable.ic_stats, "阅读统计", onStats)
    }
}

/** 进一套之后：「← 套名」，右端淡写册数（书架上只画成一套，不写数字），和搜索框一样高，进出一套时网格不上下跳。 */
@Composable
private fun SeriesBar(name: String, count: Int, onBack: () -> Unit) {
    TitleBar(null, onBack) {
        // 右缘和搁板对齐；两种字号按基线对齐，套名太长时省略的是套名
        Row(Modifier.weight(1f).padding(end = BarIconInset)) {
            Text(name, Modifier.weight(1f).alignByBaseline(), fontSize = InkType.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$count 册", Modifier.padding(start = 16.dp).alignByBaseline(), color = CaptionGray, fontSize = InkType.Caption, maxLines = 1)
        }
    }
}

/**
 * 搜索中：同一个胶囊，🔍 换成返回箭头（点了退出搜索，同返回键），中间是输入框，最右的统计换成清空（有字时才有）。
 * 框的位置、大小、输入框的起点都不变，只换图标。
 */
@Composable
private fun SearchBar(initial: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    // 文本留在本地 state：经 ViewModel 异步绕一圈会打断中文输入法的组词。
    // initial：从阅读器返回时本地 state 已丢，用 ViewModel 里的查询词接上
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    // 只在刚点开搜索时弹键盘；带着查询词从阅读器回来时不弹
    LaunchedEffect(Unit) { if (initial.isEmpty()) focus.requestFocus() }

    PillRow {
        // 和 🔍 占同一块位置（左 14 + 18 + 右 8），点区是整块高度
        Box(Modifier.fillMaxHeight().clickable(onClick = onClose), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.ic_back), "返回", Modifier.padding(start = 14.dp, end = 8.dp).size(18.dp), colorFilter = ColorFilter.tint(CaptionGray))
        }
        val style = TextStyle(color = Color.Black, fontSize = InkType.Control)
        BasicTextField(
            value = text,
            onValueChange = {
                text = it
                onQuery(it)
            },
            modifier = Modifier.weight(1f).focusRequester(focus),
            singleLine = true,
            textStyle = style,
            // 光标闪烁是 Compose 内置动画、关不掉，墨水屏上会持续局刷：直接不画光标（SPEC §2.1）
            cursorBrush = SolidColor(Color.Transparent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    field()
                }
            },
        )
        // 清空按钮的位置始终占着（和统计图标同宽），输入第一个字时输入框不会变窄
        Box(Modifier.fillMaxHeight().width(PillIconWidth)) {
            if (text.isNotEmpty()) {
                PillIcon(R.drawable.ic_close, "清空") {
                    text = ""
                    onQuery("")
                }
            }
        }
    }
}

private val ShelfBarHeight = TopBarHeight
private val PillHeight = 40.dp
private val PillIconWidth = 48.dp
// 胶囊在 56dp 顶栏里偏下（用户 2026-12-09）：居中时框顶离状态栏只有 8dp，像挂在状态栏上；下移后和状态栏、封面都隔开
private val PillTopInset = 13.dp
private val BarBelowPill = ShelfBarHeight - PillTopInset - PillHeight
// 胶囊只描一道 #999 细边、不铺灰底：彩膜屏上浅灰底几乎就是白（见 EdgeGray），细边才看得出「这里是个框」
private val PillShape = RoundedCornerShape(50)

/** 胶囊外框：左右缘对齐封面外缘（ScreenMargin）。 */
@Composable
private fun PillRow(content: @Composable RowScope.() -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(ShelfBarHeight).padding(start = ScreenMargin, end = ScreenMargin, top = PillTopInset),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            Modifier.fillMaxWidth().height(PillHeight).clip(PillShape).border(OnePx, EdgeGray, PillShape),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
private fun PillSearchIcon() {
    Image(
        painterResource(R.drawable.ic_search),
        null,
        Modifier.padding(start = 14.dp, end = 8.dp).size(18.dp),
        colorFilter = ColorFilter.tint(CaptionGray),
    )
}

/** 胶囊里的图标（放大镜、返回、清空、统计）都是同一个灰、同样粗细（用户 2026-12-30）：右边两个按 20dp 显示，描边 1.35 = 左边两个 18dp、描边 1.5。 */
@Composable
private fun PillIcon(resId: Int, description: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxHeight().width(PillIconWidth).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Image(painterResource(resId), description, Modifier.size(20.dp), colorFilter = ColorFilter.tint(CaptionGray))
    }
}

/** 48dp 触控区里居中一个 24dp 字形，字形边缘距触控区边缘 [BarIconInset]。 */
internal val BarIconInset = 12.dp

@Composable
internal fun BarIcon(resId: Int, description: String, onClick: () -> Unit) {
    Box(Modifier.size(BarHeight).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Image(painterResource(resId), description, Modifier.size(24.dp))
    }
}

@Composable
private fun CenterText(text: String, onClick: (() -> Unit)? = null) {
    Box(
        Modifier.fillMaxSize().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = InkType.Body)
    }
}

/**
 * 整屏分页网格（3 列 × 3 行，用户 2026-12-26，原 4 列）：不滚动，左右滑翻屏（用户 2026-12-28，原上下滑），瞬切（SPEC §2.6）。最后一行下面的留白里一排圆点（[PageDots]）说明在第几屏，点它的左 / 右半也能翻。
 * 每行一块搁板，封面立在板上，板下只有 [showTitles] 时才写书名。
 * [headroom] 非 null = 网格从屏幕顶上开始，第一行上方至少留这么高（主书架的搜索框浮在这里）。空行也画板：翻屏时搁板不动，只换书。
 */
@Composable
private fun PagedGrid(
    items: List<ShelfItem>,
    isPinned: (ShelfItem) -> Boolean,
    headroom: Dp?,
    showTitles: Boolean,
    progressOf: (ShelfItem) -> Float?,
    page: Int,
    onPage: (Int) -> Unit,
    onClick: (ShelfItem) -> Unit,
    onLongClick: (ShelfItem, cover: LayoutCoordinates, cell: LayoutCoordinates) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val titleHeight = with(LocalDensity.current) { TitleLine.toDp() }
        val captionHeight = BoardHeight + if (showTitles) BoardToTitle + titleHeight else 0.dp
        val widthBound = (maxWidth - ScreenMargin * 2) / COLUMNS * COVER_OF_COLUMN
        val heightBudget = maxHeight
        fun coverWidthFor(rows: Int) =
            minOf(widthBound, (heightBudget - (headroom ?: MinRowGap) - MinRowGap * (rows - 1) - MinBottomGap - captionHeight * rows) / (MAX_COVER_RATIO * rows))
        val rows = (MAX_ROWS downTo 1).firstOrNull { coverWidthFor(it) >= MinCoverWidth } ?: 1
        val coverWidth = coverWidthFor(rows)
        val coverHeight = coverWidth * MAX_COVER_RATIO   // 每格按最高的书留位

        val perPage = rows * COLUMNS
        val pageCount = ((items.size + perPage - 1) / perPage).coerceAtLeast(1)
        val current = page.coerceIn(0, pageCount - 1)
        // 高度的余量均分到网格上方、行间、下方这 rows + 1 段。
        // 搜索时框下面本来就有一截空（[BarBelowPill]），算进上方那段，看上去「框底 → 封面顶」和行间一样宽
        val content = (coverHeight + captionHeight) * rows
        val above = if (headroom == null) BarBelowPill else 0.dp
        val evenGap = (maxHeight + above - content) / (rows + 1)
        // 写书名的视图留白少：先保证底下放得开圆点，剩下的再均分
        val titledGap = minOf(evenGap, (maxHeight + above - content - MinBottomGap) / rows)
        val topGap = if (headroom == null) (titledGap - above).coerceAtLeast(MinRowGap) else evenGap.coerceAtLeast(headroom)
        val gap = if (headroom == null) titledGap else (maxHeight - content - topGap) / rows
        val bottomGap = maxHeight - topGap - content - gap * (rows - 1)
        val go = { delta: Int ->
            val target = current + delta
            if (target in 0 until pageCount) onPage(target)
        }

        // 相邻两屏的封面提前进内存缓存，翻屏时首帧就是完整画面，不会先空框再补图
        val context = LocalContext.current
        LaunchedEffect(items, current, perPage) {
            val next = (current + 1) * perPage until (current + 2) * perPage
            val previous = (current - 1) * perPage until current * perPage
            (next + previous).mapNotNull { items.getOrNull(it)?.coverPath }
                .forEach { context.imageLoader.enqueue(coverRequest(context, it)) }
        }

        Box(Modifier.fillMaxSize().horizontalPageSwipe(current, pageCount) { go(it) }) {   // 留白处也能滑
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(start = ScreenMargin, end = ScreenMargin, top = topGap),
            ) {
                val start = current * perPage
                for (r in 0 until rows) {
                    if (r > 0) Spacer(Modifier.height(gap))
                    // 空位也占格：不满一行时仍按列对齐。书到板端是列间距的一半
                    Row(Modifier.fillMaxWidth().height(coverHeight + captionHeight).board(coverHeight), horizontalArrangement = Arrangement.SpaceAround) {
                        for (c in 0 until COLUMNS) {
                            val item = items.getOrNull(start + r * COLUMNS + c)
                            if (item != null) Cell(item, isPinned(item), showTitles, progressOf(item), coverWidth, coverHeight, onLongClick = { cover, cell -> onLongClick(item, cover, cell) }) { onClick(item) }
                            else Spacer(Modifier.width(coverWidth))
                        }
                    }
                }
            }
            if (pageCount > 1) {
                PageDots(
                    current, pageCount,
                    Modifier.align(Alignment.BottomCenter).padding(horizontal = ScreenMargin).fillMaxWidth().height(bottomGap),
                ) { go(it) }
            }
        }
    }
}

/** 记一份布局坐标；不是 state，写它不引起重组。 */
private class CoordinatesHolder(var value: LayoutCoordinates? = null)

/**
 * 按下不做视觉反馈：试过 Kindle 式的「按下封面反相」，录屏看到阅读器的白页在点击后 60ms 就盖上来了，
 * 反相根本来不及显示，只多一帧。白页本身就是「点中了」的反馈。
 */
@Composable
private fun Cell(item: ShelfItem, pinned: Boolean, showTitle: Boolean, progress: Float?, coverWidth: Dp, coverHeight: Dp, onLongClick: (cover: LayoutCoordinates, cell: LayoutCoordinates) -> Unit, onClick: () -> Unit) {
    // 只记下布局坐标，长按时才换算：菜单的尖角要指着封面本身（封面高矮不一）
    val coverAt = remember { CoordinatesHolder() }
    val cellAt = remember { CoordinatesHolder() }
    val openMenu = {
        val cell = cellAt.value?.takeIf { it.isAttached }
        if (cell != null) onLongClick(coverAt.value?.takeIf { it.isAttached } ?: cell, cell)
    }
    // 给读屏合成一句：书名、册数和进度（子元素的文字不再单独读）
    val description = buildString {
        if (pinned) append("置顶，")
        append(item.title)
        if (item is ShelfItem.Set) append("，共 ${item.count} 本")
        if (progress != null) append("，已读 ${(progress * 100).roundToInt()}%")
    }
    Column(
        // 长按 = 置顶 / 移出书架 / 删除（ShelfItemMenu）
        Modifier.width(coverWidth).onPlaced { cellAt.value = it }.combinedClickable(onLongClick = openMenu, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onLongClick("更多操作") { openMenu(); true }
            },
    ) {
        // 这一格按最高的封面留位，书贴着底边（搁板）放
        Box(Modifier.size(coverWidth, coverHeight), contentAlignment = Alignment.BottomStart) {
            val behind = if (item is ShelfItem.Set) (item.count - 1).coerceIn(0, MAX_BEHIND) else 0
            val path = item.coverPath
            if (path != null) {
                Cover(path, behind, Modifier.onPlaced { coverAt.value = it })
            } else {
                // 占位封面：白底黑字书名，像一张只有字的素封面。白底要自己铺：整行的搁板后缘线先画，会从透明的书身穿过来
                Box(Modifier.size(coverWidth, coverWidth * BLANK_COVER_RATIO).onPlaced { coverAt.value = it }.bookBody(behind).background(Color.White)) {
                    Text(
                        item.title,
                        Modifier.padding(10.dp),
                        fontFamily = FontFamily.Serif,   // 设备有 Noto Serif CJK：像一张只印了书名的素封面
                        fontSize = InkType.Caption,
                        lineHeight = TitleLine,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        // 搁板由整行一起画，这里只画书和板的接触：书脚下一道深线，浅色封面也站得住；右边台面上一块影子
        val volumes = if (item is ShelfItem.Set) (item.count - 1).coerceIn(0, MAX_BEHIND) else 0
        Canvas(Modifier.fillMaxWidth().height(BoardHeight)) {
            contact(volumes)
            if (pinned) ribbon()
        }
        // 中间省略：同一套的书名前缀相同、区别在末尾（「… - 卷01」），尾部省略会让一整屏看起来一模一样
        if (showTitle) Text(
            item.title,
            Modifier.padding(top = BoardToTitle),
            color = CaptionGray,
            fontSize = InkType.Caption,
            lineHeight = TitleLine,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
    }
}

/**
 * 把一张封面画成一本有厚度的书，只用几根 1px 线：封面左缘一道书脊压痕（一暗一亮，深浅封面上都看得见）；
 * 右边在封面之外露出书口——白底、[PAGE_EDGES] 层线，最外一层深一点是封底，越往后上下各收一点（近大远小，和搁板同一个视角）。
 * 试过把页边画在书的上方：像一叠文件夹。
 * [behind] > 0 = 一套：后面再露出这么多卷（[volumesBehind]）。
 */
@Composable
private fun Modifier.bookBody(behind: Int, shell: Color = EdgeGray): Modifier = this
    .drawBehind {
        volumesBehind(behind, shell)
        val pitch = PageEdgePitch.roundToPx().toFloat()
        val depth = pitch * PAGE_EDGES
        val top = CoverCorner.toPx() * 0.6f   // 从封面圆角收完的地方开始
        fun topAt(d: Float) = top + d / 2
        fun bottomAt(d: Float) = size.height - d / 3
        drawPath(
            Path().apply {
                moveTo(size.width, topAt(0f)); lineTo(size.width + depth, topAt(depth))
                lineTo(size.width + depth, bottomAt(depth)); lineTo(size.width, bottomAt(0f)); close()
            },
            Color.White,
        )
        for (i in 1..PAGE_EDGES) {
            val d = pitch * i
            drawRect(if (i < PAGE_EDGES) EdgeGray else SecondaryInk, Offset(size.width + d - 1f, topAt(d)), Size(1f, bottomAt(d) - topAt(d)))
        }
        drawLine(SecondaryInk, Offset(size.width, topAt(0f)), Offset(size.width + depth, topAt(depth)), strokeWidth = 1f)
        drawLine(SecondaryInk, Offset(size.width, bottomAt(0f)), Offset(size.width + depth, bottomAt(depth)), strokeWidth = 1f)
    }
    .clip(CoverShape)
    .border(OnePx, EdgeGray, CoverShape)
    .drawWithContent {
        drawContent()
        val x = SpineCrease.roundToPx().toFloat()
        drawRect(Color.Black, Offset(x, 1f), Size(1f, size.height - 1f), alpha = 0.45f)
        drawRect(Color.White, Offset(x + 1f, 1f), Size(1f, size.height - 1f), alpha = 0.55f)
    }

/**
 * 一行的搁板，书脚在 [top]：浅木色台面（后缘略窄的梯形）+ 深一档的板沿，板沿底边 1px 深线收口。
 * 立体感全靠这几块平涂，不用模糊的阴影和渐变——彩膜上会抖成脏点。横线都取整到像素，不发虚。
 * 试过：只勾线、板沿一道细灰（2026-12-26，像线框图，和彩色封面不在一个世界里）、整条涂灰（又重又像滚动条）、上下两道线的空心板（像双划线，没有进深）、把进度涂在板沿上（一排黑块，杂乱）。
 */
private fun Modifier.board(top: Dp): Modifier = drawBehind {
    val base = top.roundToPx()
    val back = (base - BoardBehind.roundToPx()).toFloat()
    val bottom = (base + BoardHeight.roundToPx()).toFloat()
    val lip = bottom - BoardLip.roundToPx()
    val taper = BoardTaper.roundToPx().toFloat()
    drawPath(
        Path().apply { moveTo(taper, back); lineTo(size.width - taper, back); lineTo(size.width, lip); lineTo(0f, lip); close() },
        WoodTop,
    )
    drawRect(WoodFront, Offset(0f, lip), Size(size.width, bottom - lip))
    drawRect(WoodEdge, Offset(0f, bottom - 1f), Size(size.width, 1f))
}

/**
 * 书立在板上的两笔（原点 = 书脚左端）：脚下一道深线，连书口一起；右边台面上一块斜的影子，光从左上来，和书口同一个方向。
 * [volumes] = 后面还露着几卷，影子从最右那一卷起。
 */
private fun DrawScope.contact(volumes: Int) {
    val right = size.width + PageEdgePitch.roundToPx() * PAGE_EDGES + VolumeShift.roundToPx() * volumes
    val back = -(BoardBehind.roundToPx() - 1.dp.roundToPx() * volumes).toFloat()
    val shade = ShadeWidth.toPx()
    val front = BoardFront.roundToPx() * 0.6f
    drawPath(
        Path().apply { moveTo(right, back); lineTo(right + shade * 0.6f, back); lineTo(right + shade, front); lineTo(0f, front); lineTo(0f, 0f); lineTo(right, 0f); close() },
        WoodShade,
    )
    drawRect(WoodEdge, size = Size(size.width + PageEdgePitch.roundToPx() * PAGE_EDGES, 1f))
}

/**
 * 置顶标记（用户 2026-12-28，取代封面左上角的图钉角标）：一条书签带从书脚垂下来，搭过搁板边沿，尾端剪成燕尾。
 * 画在行间的留白里（超出这块画布的高度），不挡封面，深浅封面上都一样清楚。台面转到板沿的地方压一道折痕，才像搭过去、不像贴上去。
 */
private fun DrawScope.ribbon() {
    val width = RibbonWidth.roundToPx().toFloat()
    val left = size.width - RibbonEnd.roundToPx() - width
    val top = 1f   // 让开书脚的接触线
    val bottom = RibbonLength.roundToPx().toFloat()
    drawPath(
        Path().apply {
            moveTo(left, top); lineTo(left + width, top); lineTo(left + width, bottom)
            lineTo(left + width / 2, bottom - RibbonNotch.toPx()); lineTo(left, bottom); close()
        },
        RibbonRed,
    )
    drawRect(RibbonFold, Offset(left, BoardFront.roundToPx() - 1f), Size(width, 2f))
}

/**
 * 一套里排在第一卷后面的 [count] 卷：每卷只露右边一条书壳——[color]（第一卷书口那一侧的颜色，见 [shellColor]）、1px 深边、右上小圆角，逐卷往右错、矮一截，书脚略高（近大远小，仍落在台面上）。
 * 试过：每卷都画成白页边（只像一本更厚的书）、白书壳（线条发虚，远看分不出是一套）、一律实灰（像封面的阴影，不像书）。
 */
private fun DrawScope.volumesBehind(count: Int, color: Color) {
    val pages = (PageEdgePitch.roundToPx() * PAGE_EDGES).toFloat()   // 第一卷自己的书口
    val left = size.width / 2                                        // 左半边反正被封面挡住
    val corner = CornerRadius(CoverCorner.toPx())
    for (v in count downTo 1) {   // 从最远的一卷画起
        val right = size.width + pages + VolumeShift.roundToPx() * v
        val top = (VolumeDrop.roundToPx() * v).toFloat()
        val bottom = size.height - 1.dp.roundToPx() * v
        fun outline(inset: Float) = Path().apply {
            addRoundRect(RoundRect(Rect(left, top + inset, right - inset, bottom - inset), topRight = corner))
        }
        drawPath(outline(0f), SecondaryInk)
        drawPath(outline(1f), color)
    }
}

/**
 * 缩略图在扫描时已经缩到书架上的像素宽（[shelfCoverWidthPx]）、按墨水屏调过色，这里 1:1 贴上，高度就是图的高度；
 * 只有矮窗口（键盘弹出）才等比缩小。
 * 1px 浅灰描边压在最外一圈：浅色封面靠它和白底分开，又不像黑框那样把封面「框死」（微信读书也是浅灰细边）。
 * 加载完成前什么都不画（尺寸未知），不闪空框。
 */
@Composable
private fun Cover(path: String, behind: Int, modifier: Modifier) {
    val painter = rememberAsyncImagePainter(coverRequest(LocalContext.current, path))
    val loaded = painter.intrinsicSize.isSpecified
    val shell = if (behind > 0 && loaded) shellColor(path) else EdgeGray
    Image(
        painter = painter,
        contentDescription = null,
        // 没加载好时 Image 会撑满整格，描边就成了一个空框
        modifier = if (loaded) modifier.bookBody(behind, shell) else modifier,
        contentScale = ContentScale.Fit,
    )
}

/** 算过的书壳颜色（封面路径 → 颜色）：翻屏、返回时不重算。只在主线程碰。 */
private val shellColors = HashMap<String, Color>()

/**
 * 一套后面几卷的书壳颜色 = 封面靠书口那一条的平均色，压暗一点：同一套书的装帧本来就是一个颜色。
 * 太浅的压到 [SHELL_MAX_LUMA]，不然和白色的书口分不开。
 */
private fun shellColor(path: String): Color = shellColors.getOrPut(path) {
    // 另外按 1/4 解一小张来量：Coil 手里那张是硬件位图，读像素要从显卡拷回来，冷启动会慢几十毫秒
    val small = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 4 }) ?: return EdgeGray
    val strip = (small.width / 12).coerceAtLeast(1)
    val px = IntArray(strip * small.height)
    small.getPixels(px, 0, strip, small.width - strip, 0, strip, small.height)
    Color(shellColorOf(px))
}

internal fun shellColorOf(pixels: IntArray): Int {
    var r = 0L
    var g = 0L
    var b = 0L
    for (p in pixels) {
        r += p shr 16 and 0xFF
        g += p shr 8 and 0xFF
        b += p and 0xFF
    }
    val n = pixels.size.coerceAtLeast(1)
    val luma = (r * 0.213 + g * 0.715 + b * 0.072) / n
    val scale = minOf(SHELL_DARKEN, if (luma > 0) SHELL_MAX_LUMA / luma else 1.0)
    fun channel(sum: Long) = (sum * scale / n).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}

private const val SHELL_DARKEN = 0.85
private const val SHELL_MAX_LUMA = 165.0

/** 缩略图本身就是展示像素，按原尺寸解码（不缩放），缓存 key 才能和预取的请求对上。 */
internal fun coverRequest(context: Context, path: String): ImageRequest =
    ImageRequest.Builder(context).data(File(path)).size(CoilSize.ORIGINAL).build()
