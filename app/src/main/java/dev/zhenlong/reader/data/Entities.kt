package dev.zhenlong.reader.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * TEXT / MANGA 是自动判定的结果，同时也是阅读模式；WEB 只会出现在 kindOverride 里：
 * 用户手动选的「原版」模式——用 Readium（WebView）还原出版商的版式，慢，留给版式复杂的书。
 */
enum class BookKind { TEXT, MANGA, WEB }

@Entity
data class Series(
    @PrimaryKey val id: String,       // 文件夹 URI 的 hash
    val folderUri: String,
    val name: String,
    val coverPath: String?,           // 缓存缩略图本地路径
)

@Entity(indices = [Index("seriesId")])
data class Book(
    @PrimaryKey val id: String,       // 文件 URI 的 hash
    val fileUri: String,
    val seriesId: String?,            // null = 根目录单本
    val title: String,
    val author: String?,
    val fileName: String,
    val kind: BookKind,
    val kindOverride: BookKind?,      // 用户手动切换
    val coverPath: String?,
    val lastModified: Long,
    val size: Long,
    val locatorJson: String?,         // TEXT 进度
    val pageIndex: Int?,              // MANGA 进度
    val pageCount: Int?,              // MANGA 总页
    val lastOpenedAt: Long?,
    val progress: Float? = null,      // 全书读到几成（0–1），书架「最近阅读」行显示用；文字书是估算（PageEstimator）
    val addedAt: Long? = null,        // 第一次扫到 / 从搜索里加回书架的时间（v7 起）；之前就在库里的是 null。同一次扫描进来的都一样
    val fingerprint: String? = null,  // 内容指纹（[dev.zhenlong.reader.scan.ZipReader.fingerprint]，v8 起）：改名 / 移动后认出是同一本；"" = 文件是坏的，算不出；null = 还没算
)

/** 扫描结果配上库里当前那一行（[current]，null = 新书）的阅读状态。pageCount 不留：文件可能换了内容，页数未必还对。 */
fun Book.withReadStateOf(current: Book?): Book = if (current == null) this else copy(
    kind = current.kind,
    kindOverride = current.kindOverride,
    locatorJson = current.locatorJson,
    pageIndex = current.pageIndex,
    lastOpenedAt = current.lastOpenedAt,
    progress = current.progress,
    addedAt = current.addedAt,
)

/** 读过的一本书的阅读状态（Book 的几列）：书架的排序和进度条只看这个，读书时常驻订阅，比整个书库轻得多。 */
data class ReadState(
    val id: String,
    val seriesId: String?,
    val lastOpenedAt: Long,
    val progress: Float?,
)

/**
 * 划线（只有原生「文字」模式有）。位置是 [dev.zhenlong.reader.reader.text.ChapterParser] 输出里的字符偏移，
 * 和进度的 charOffset 同一个坐标系：改了 ChapterParser 的输出（多 / 少了字）就会错位。[text] 存一份摘录给划线列表用。
 * 按章节文档路径（ZIP 里的条目名）记，不按章节序号：序号只是阅读顺序里的位置。
 */
@Entity(indices = [Index("bookId")])
data class Highlight(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: String,
    val document: String,
    val startOffset: Int,
    val endOffset: Int,
    val color: Int,                   // HighlightColors 里的序号；4 = 查过的词（波浪线，LOOKUP_MARK）
    val text: String,
    val createdAt: Long,
    val chapterTitle: String? = null,   // 划线时所在章的目录标题（v4 起），导出的文本文件里用；之前的划线是 null
)

/**
 * 用户对书架上一项（单本 / 一套 / 套内一卷，[key] = [ShelfItem.key]）的安排：置顶、移出书架。
 * 单独一张表，不放进 Book / Series：Series 每次扫描整表重建，扫描也不该碰用户状态。
 * 文件还在、只是不上书架（[hidden]）的书照样能搜到，搜索里长按可以加回来。
 */
@Entity
data class ShelfMark(
    @PrimaryKey val key: String,
    val pinnedAt: Long?,              // 非 null = 置顶；越晚置顶的越靠前
    val hidden: Boolean,
)

/**
 * 一本书某一天读了多久（秒）。按天存，「今天 / 本周 / 累计」都从这张表现算。计时见 [dev.zhenlong.reader.reader.ReadingClock]：
 * 只在停表（离开阅读页 / 熄屏 / 切后台）时写一次，翻页不写库。删书不删时长（同划线：书回来 id 不变）。
 */
@Entity(primaryKeys = ["bookId", "day"])
data class ReadingDay(
    val bookId: String,
    val day: Long,                    // LocalDate.toEpochDay()，本地日期
    val seconds: Int,
)

/**
 * 查过的词（用户 2026-12-23）：和划线存在同一张表里，[Highlight.color] 用这个序号，画成字下一道波浪线、点一下重看释义。
 * 目录页和导出文本里都和划线分开列（用户 2026-12-30）。
 */
const val LOOKUP_MARK = 4

val Highlight.isLookup: Boolean get() = color == LOOKUP_MARK
