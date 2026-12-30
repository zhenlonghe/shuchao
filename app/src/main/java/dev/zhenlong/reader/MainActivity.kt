package dev.zhenlong.reader

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.zhenlong.reader.reader.ARG_NEXT_VOLUME
import dev.zhenlong.reader.reader.ReaderScreen
import dev.zhenlong.reader.ui.InkTheme
import dev.zhenlong.reader.ui.BookStatsScreen
import dev.zhenlong.reader.ui.StatsScreen
import dev.zhenlong.reader.ui.ShelfScreen
import dev.zhenlong.reader.ui.preloadFirstStats
import kotlinx.coroutines.launch

/** FragmentActivity：Readium 的 EPUB 渲染器是个 Fragment。 */
class MainActivity : FragmentActivity() {

    /** 阅读器在前台时接管音量键 / 翻页键；参数 true = 下一页。 */
    var pageKeyHandler: ((forward: Boolean) -> Unit)? = null
        private set

    fun takePageKeys(handler: (Boolean) -> Unit) {
        pageKeyHandler = handler
    }

    /** 只收回自己的：直接换到下一卷时，新阅读页接管可能早于旧阅读页离开。 */
    fun releasePageKeys(handler: (Boolean) -> Unit) {
        if (pageKeyHandler === handler) pageKeyHandler = null
    }

    /** 现在有几个阅读页要全屏（换卷的一瞬间是两个）；归零才还原状态栏。 */
    var immersivePages = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        // 不恢复旧状态：进程被杀后 FragmentManager 会在书还没重新打开时就去重建 Readium 的 Fragment 而崩溃。
        // 代价只是回到书架；阅读位置存在库里，不受影响。
        super.onCreate(null)
        // 内容始终铺满整个窗口、自己让开系统栏和键盘：进出阅读器时状态栏的隐现只动顶上那一条，
        // 不会让整页重新布局；键盘弹出时窗口也不缩小（窗口是透明的，缩小会漏出桌面）。
        // 书架 / 统计用系统状态栏（用户 2026-11-01：不再自绘时间电量），阅读器里沉浸（ReaderScreen.Immersive）
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            InkTheme {
                val nav = rememberNavController()
                NavHost(
                    navController = nav,
                    startDestination = "shelf",
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    composable("shelf") {
                        ShelfScreen(
                            onOpenBook = { nav.navigate("reader/${it.id}") },
                            // 先把第一屏的小封面读进内存再切过去，不会先空着再补图；等的时候连点两下也只开一页
                            onOpenStats = {
                                lifecycleScope.launch {
                                    preloadFirstStats(application as ReaderApp)
                                    nav.navigate("stats") { launchSingleTop = true }
                                }
                            },
                        )
                    }
                    composable("stats") { StatsScreen(onBack = { nav.popBackStack() }, onOpenBook = { nav.navigate("stats/$it") }) }
                    composable("stats/{bookId}") { entry ->
                        BookStatsScreen(checkNotNull(entry.arguments?.getString("bookId")), onBack = { nav.popBackStack() })
                    }
                    composable(
                        "reader/{bookId}?$ARG_NEXT_VOLUME={$ARG_NEXT_VOLUME}",
                        arguments = listOf(navArgument(ARG_NEXT_VOLUME) { type = NavType.BoolType; defaultValue = false }),
                    ) {
                        ReaderScreen(
                            onBack = { nav.popBackStack() },
                            // 换掉当前这一页而不是叠上去：返回键仍然直接回书架
                            onNextVolume = { nav.navigate("reader/$it?$ARG_NEXT_VOLUME=true") { popUpTo("shelf") } },
                        )
                    }
                }
            }
        }
    }

    private val readingClock by lazy { (application as ReaderApp).readingClock }

    // 阅读计时的打点：任何一次触摸 / 按键都算「还在读」（没在读时是空操作）。在分发入口打，三种阅读模式、WebView 里的点按都覆盖到
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) readingClock.poke()
        return super.dispatchTouchEvent(event)
    }

    // 在分发入口拦：焦点在 WebView 上，等到 onKeyDown 时音量已经被系统调了
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) readingClock.poke()
        val handler = pageKeyHandler ?: return super.dispatchKeyEvent(event)
        val forward = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> true
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_LEFT -> false
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) handler(forward)
        return true
    }
}
