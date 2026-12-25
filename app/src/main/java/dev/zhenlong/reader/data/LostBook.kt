package dev.zhenlong.reader.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 从书库里消失了的书，留着它的阅读状态（用户 2026-12-25）。书的 id 是文件地址的 hash，改名 / 挪文件夹 / 换书库根目录后 id 就变了，
 * 进度、划线、时长、置顶都会断开。扫描时消失的书先挪到这张表，再按内容（[fingerprint]）到书库里找同一本，找到就把状态接过去（[matchLost]）；
 * 找不到就一直留着，哪天文件回来了还接得上。从备份恢复也走这条路（[Backup]）。
 * 只有长按菜单里亲手删掉的书不进来。
 */
@Entity
data class LostBook(
    @PrimaryKey val id: String,
    val fingerprint: String?,
    val lastModified: Long,
    val size: Long,
    val seriesId: String?,
    val title: String,
    val kind: BookKind,
    val kindOverride: BookKind?,
    val locatorJson: String?,
    val pageIndex: Int?,
    val pageCount: Int?,
    val lastOpenedAt: Long?,
    val progress: Float?,
    val addedAt: Long?,
)

fun Book.toLost() = LostBook(
    id, fingerprint, lastModified, size, seriesId, title, kind, kindOverride, locatorJson, pageIndex, pageCount, lastOpenedAt, progress, addedAt,
)

/**
 * 消失的书 → 现在书库里的同一本，一对一。先认同一个地址（文件拿走又放回来），再认内容相同的；
 * 还没算过指纹就消失了的（升级后第一次扫描之前改的名）退一步认「大小、修改时间、书名都相同」——改名、移动不动这三样（书名是 EPUB 里写的）。
 * 有好几个副本时先给没读过的那本。
 */
fun matchLost(lost: List<LostBook>, present: List<Book>): List<Pair<LostBook, Book>> {
    if (lost.isEmpty()) return emptyList()
    val free = present.associateByTo(LinkedHashMap()) { it.id }
    val pairs = ArrayList<Pair<LostBook, Book>>()
    fun pair(l: LostBook, b: Book) {
        pairs += l to b
        free.remove(b.id)
    }
    val moved = lost.filter { l -> free[l.id]?.let { pair(l, it) } == null }
    val byContent = free.values.filter { !it.fingerprint.isNullOrEmpty() }.groupBy { it.fingerprint }
    val byStamp = free.values.groupBy { Triple(it.size, it.lastModified, it.title) }
    for (l in moved.sortedByDescending { it.lastOpenedAt ?: 0 }) {
        val same = if (!l.fingerprint.isNullOrEmpty()) byContent[l.fingerprint] else byStamp[Triple(l.size, l.lastModified, l.title)]
        same.orEmpty().filter { it.id in free }.minByOrNull { it.lastOpenedAt ?: 0 }?.let { pair(l, it) }
    }
    return pairs
}
