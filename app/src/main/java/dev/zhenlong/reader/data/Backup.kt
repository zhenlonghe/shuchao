package dev.zhenlong.reader.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 阅读状态的备份（用户 2026-12-25）：进度、划线、时长、置顶 / 移出，写成书库根目录里的一个 [FILE_NAME]，和 [HighlightExport] 同一个时机
 * （读完一段、改了划线之后）。重装 / 恢复出厂 / 换设备后库是空的，选书库文件夹时自动读回来：书一律先当作「消失的书」放进 [LostBook]，
 * 扫描完按内容接到现在的文件上，所以书换了位置也对得上。库里已经有阅读记录时绝不读它。
 */
data class Backup(
    val books: List<LostBook>,
    val highlights: List<Highlight>,
    val days: List<ReadingDay>,
    val marks: List<ShelfMark>,
) {
    /** 没有任何值得留的东西。空的绝不写：刚重装、还没恢复时会把好的备份盖掉。 */
    val isBlank get() = highlights.isEmpty() && days.isEmpty() && marks.isEmpty() && books.none { it.lastOpenedAt != null }

    fun toJson(): String = JSONObject()
        .put("version", 1)
        .put("books", books.toArray { b ->
            put("id", b.id).put("fingerprint", b.fingerprint).put("modified", b.lastModified).put("size", b.size).put("series", b.seriesId)
                .put("title", b.title).put("kind", b.kind.name).put("mode", b.kindOverride?.name).put("locator", b.locatorJson)
                .put("page", b.pageIndex).put("pages", b.pageCount).put("opened", b.lastOpenedAt).put("progress", b.progress?.toDouble()).put("added", b.addedAt)
        })
        .put("highlights", highlights.toArray { h ->
            put("book", h.bookId).put("document", h.document).put("start", h.startOffset).put("end", h.endOffset).put("color", h.color)
                .put("text", h.text).put("created", h.createdAt).put("chapter", h.chapterTitle)
        })
        .put("days", days.toArray { d -> put("book", d.bookId).put("day", d.day).put("seconds", d.seconds) })
        .put("marks", marks.toArray { m -> put("key", m.key).put("pinned", m.pinnedAt).put("hidden", m.hidden) })
        .toString(1)

    companion object {
        const val FILE_NAME = "MoanBackup.json"

        /** 只留有用户状态的书：没翻开过、没置顶、没划线的，重扫就有，不用备份。 */
        fun of(books: List<Book>, lost: List<LostBook>, highlights: List<Highlight>, days: List<ReadingDay>, marks: List<ShelfMark>): Backup {
            val used = HashSet<String>()
            highlights.mapTo(used) { it.bookId }
            days.mapTo(used) { it.bookId }
            marks.mapTo(used) { it.key }
            // 置顶 / 移出的是一整套时 key 是套的 id：留一卷带着套的 id，恢复后才知道这套现在叫什么
            val seriesSeen = HashSet<String>()
            val keep = (books.map { it.toLost() } + lost).filter { b ->
                b.lastOpenedAt != null || b.id in used || (b.seriesId != null && b.seriesId in used && seriesSeen.add(b.seriesId))
            }
            return Backup(keep.sortedBy { it.id }, highlights, days.sortedWith(compareBy({ it.day }, { it.bookId })), marks.sortedBy { it.key })
        }

        /** 坏文件 / 不认识的版本抛异常。 */
        fun parse(json: String): Backup {
            val root = JSONObject(json)
            require(root.getInt("version") == 1) { "unknown backup version" }
            return Backup(
                books = root.list("books") {
                    LostBook(
                        id = getString("id"), fingerprint = text("fingerprint"), lastModified = getLong("modified"), size = getLong("size"), seriesId = text("series"),
                        title = getString("title"), kind = BookKind.valueOf(getString("kind")), kindOverride = text("mode")?.let(BookKind::valueOf),
                        locatorJson = text("locator"), pageIndex = long("page")?.toInt(), pageCount = long("pages")?.toInt(), lastOpenedAt = long("opened"),
                        progress = if (isNull("progress")) null else getDouble("progress").toFloat(), addedAt = long("added"),
                    )
                },
                highlights = root.list("highlights") {
                    Highlight(
                        bookId = getString("book"), document = getString("document"), startOffset = getInt("start"), endOffset = getInt("end"),
                        color = getInt("color"), text = getString("text"), createdAt = getLong("created"), chapterTitle = text("chapter"),
                    )
                },
                days = root.list("days") { ReadingDay(getString("book"), getLong("day"), getInt("seconds")) },
                marks = root.list("marks") { ShelfMark(getString("key"), long("pinned"), getBoolean("hidden")) },
            )
        }

        private fun <T> List<T>.toArray(write: JSONObject.(T) -> Unit) = JSONArray().also { a -> forEach { item -> a.put(JSONObject().apply { write(item) }) } }
        private fun <T> JSONObject.list(name: String, read: JSONObject.() -> T): List<T> = getJSONArray(name).let { a -> List(a.length()) { a.getJSONObject(it).read() } }
        private fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)
        private fun JSONObject.long(name: String): Long? = if (isNull(name)) null else getLong(name)
    }
}
