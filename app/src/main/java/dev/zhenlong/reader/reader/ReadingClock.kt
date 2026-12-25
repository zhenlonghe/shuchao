package dev.zhenlong.reader.reader

/**
 * 阅读计时（用户 2026-12-09）。只在阅读页前台走表：[start] / [stop] 跟着阅读页的 ON_START / ON_STOP（熄屏、切后台、离开都会停）；
 * 期间每次操作（触摸、按键——翻页、点工具条都算，见 MainActivity）调一次 [poke]。
 * 读了多久 = 相邻两次操作的间隔之和，每段最多算 [capMs]（KOReader 的做法）：放下设备没熄屏，最多多算这一段。
 * 纯内存，停表时才把这一段交给 [persist] 一次性写库；翻页路径上只有一次减法。全部调用都在主线程。
 */
class ReadingClock(
    private val now: () -> Long,                                   // 单调时钟（elapsedRealtime），不受改系统时间影响
    private val persist: (bookId: String, seconds: Int) -> Unit,
    private val capMs: Long = CAP_MS,
) {
    private var bookId: String? = null
    private var last = 0L
    private var pendingMs = 0L

    fun start(bookId: String) {
        if (this.bookId == bookId) return
        stop()
        this.bookId = bookId
        last = now()
    }

    fun poke() {
        if (bookId == null) return
        val t = now()
        pendingMs += (t - last).coerceIn(0, capMs)
        last = t
    }

    /** [of]：只停这本书的表。直接换到下一卷时，新书的 [start] 可能先于旧页面的停表，不能把新的停掉。 */
    fun stop(of: String? = null) {
        val id = bookId ?: return
        if (of != null && of != id) return
        poke()
        bookId = null
        // 不足一秒的零头留到下次
        val seconds = (pendingMs / 1000).toInt()
        pendingMs -= seconds * 1000L
        if (seconds > 0) persist(id, seconds)
    }

    companion object {
        const val CAP_MS = 5 * 60_000L
    }
}
