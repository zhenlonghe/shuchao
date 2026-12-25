package dev.zhenlong.reader.reader

/**
 * 跳走之前的位置，按返回键一步步退回去（用户 2026-12-25）：目录、进度条、划线列表、正文链接都算跳。
 * 跳过去之后连着翻了 [stay] 页，就是在那儿读下去了：来处作废，返回键恢复成退出这本书。
 */
class JumpTrail<T : Any>(private val stay: Int = STAY_PAGES) {
    private val places = ArrayDeque<T>()
    private var turned = 0

    fun leave(from: T) {
        turned = 0
        if (places.lastOrNull() == from) return
        places.addLast(from)
        if (places.size > MAX_PLACES) places.removeFirst()
    }

    fun turned() {
        if (places.isNotEmpty() && ++turned >= stay) clear()
    }

    /** 最近的来处，取出即删；没有 = null。 */
    fun back(): T? {
        turned = 0
        return places.removeLastOrNull()
    }

    fun clear() {
        places.clear()
        turned = 0
    }

    private companion object {
        const val STAY_PAGES = 5
        const val MAX_PLACES = 20
    }
}
