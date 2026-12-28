package dev.zhenlong.reader.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import dev.zhenlong.reader.data.Book
import dev.zhenlong.reader.data.BookKind
import dev.zhenlong.reader.data.LibraryDao
import dev.zhenlong.reader.data.Series
import dev.zhenlong.reader.ui.MAX_COVER_RATIO
import dev.zhenlong.reader.ui.MIN_COVER_RATIO
import dev.zhenlong.reader.ui.shelfCoverWidthPx
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import dev.zhenlong.reader.data.Backup
import dev.zhenlong.reader.data.LibraryFiles
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 书 / 套的 id：URI 的 SHA-1 取前 10 字节、小写十六进制（20 个字符）。是库里的主键，算法不能变。
 * 不用 `"%02x".format`：Android 上 String.format 很慢，增量重扫时 300 多本书光算 id 就要几十毫秒。
 */
internal fun shortId(s: String): String {
    val digest = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
    val out = CharArray(20)
    for (i in 0 until 10) {
        val b = digest[i].toInt() and 0xFF
        out[i * 2] = HEX[b ushr 4]
        out[i * 2 + 1] = HEX[b and 0x0F]
    }
    return String(out)
}

private val HEX = "0123456789abcdef".toCharArray()

sealed interface ScanState {
    data object Idle : ScanState
    data class Running(val done: Int, val total: Int) : ScanState
    data class Failed(val message: String) : ScanState
}

class LibraryScanner(private val context: Context, private val dao: LibraryDao) {

    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state

    private val mutex = Mutex()
    private val coverDir = File(context.filesDir, "covers")
    // 缩略图的处理方式变了就改版本号：下次扫描全部重做（见 doScan），ReaderApp 启动时发现版本不对会主动扫一次
    private val thumbVersionMarker = File(coverDir, ".v$THUMB_VERSION")
    private val thumbWidth = shelfCoverWidthPx(context.resources.displayMetrics)
    private val order = NaturalOrder()
    private val parseDispatcher = Dispatchers.IO.limitedParallelism(PARSE_PARALLELISM)
    private val walkDispatcher = Dispatchers.IO.limitedParallelism(WALK_PARALLELISM)

    private class FoundFile(val uri: Uri, val name: String, val lastModified: Long, val size: Long)
    private class FoundSeries(val docId: String, val name: String) {
        val books = ArrayList<FoundFile>()
        var cover: FoundFile? = null
    }

    /** 缩略图是旧版处理方式生成的（升级后第一次启动）。 */
    fun thumbnailsOutdated(): Boolean = !thumbVersionMarker.exists()

    /** 只在用户操作（选目录 / 点重新扫描 / 书架下拉刷新）和升级后重做缩略图时调用。已在扫描中则忽略。 */
    suspend fun scan(root: Uri) {
        if (!mutex.tryLock()) return
        try {
            _state.value = ScanState.Running(0, 0)
            val started = SystemClock.uptimeMillis()
            withContext(Dispatchers.IO) { doScan(root) }
            Log.i(TAG, "scan finished in ${SystemClock.uptimeMillis() - started}ms")
            _state.value = ScanState.Idle
        } catch (e: Exception) {
            Log.w(TAG, "scan failed", e)
            _state.value = ScanState.Failed("无法读取书库文件夹")
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun doScan(root: Uri) {
        coverDir.mkdirs()
        // 缩略图版本变了：所有书重新解析（封面要从 ZIP 里重新取）。旧图留到收尾再删，扫完之前书架还在用
        val rebuildThumbs = thumbnailsOutdated()

        // 库是空的（重装、恢复出厂、换设备）而书库里有备份：先把阅读状态读回来，收尾时接到扫到的书上
        if (dao.hasNoUserState()) restoreBackup(root)

        // 1. 遍历目录树
        // 每个文件夹一次 SAF 查询，系统那边每个条目 ≈ 2ms（真机 9 个文件夹串行 ≈ 1s）：顶层列完后各套的文件夹并行查
        val singles = ArrayList<FoundFile>()
        val dirs = ArrayList<FoundSeries>()
        listChildren(root, DocumentsContract.getTreeDocumentId(root)) { docId, name, mime, modified, size ->
            when {
                name.isHidden() -> {}
                mime == Document.MIME_TYPE_DIR -> dirs += FoundSeries(docId, name)
                name.isEpub() ->
                    singles += FoundFile(DocumentsContract.buildDocumentUriUsingTree(root, docId), name, modified, size)
            }
        }
        coroutineScope {
            dirs.map { series -> async(walkDispatcher) { collectSeries(root, series.docId, series, topLevel = true) } }.awaitAll()
        }
        val seriesList = dirs.filter { it.books.isNotEmpty() }

        // 2. 增量解析：未变化的直接沿用，其余并行解析；按原顺序 await，落库和进度保持单线程
        val existing = dao.allBooks().associateBy { it.id }
        // 重做缩略图时每本的封面路径都会变：攒到最后一次写，否则每落一批书架就换一次封面，墨水屏反复刷
        val inBatches = !rebuildThumbs || existing.isEmpty()
        val scanTime = System.currentTimeMillis()   // 这次新进来的书共用一个加入时间：彼此之间仍按书名排
        val total = singles.size + seriesList.sumOf { it.books.size }
        var done = 0
        var lastTick = 0L
        _state.value = ScanState.Running(0, total)

        val seen = HashSet<String>(total * 2)
        val keep = HashSet<String>()   // 在用的封面。按实际路径收：没变的书可能沿用旧文件名（b_<id>.jpg）
        val pending = ArrayList<Book>()
        val fingerprints = java.util.concurrent.ConcurrentHashMap<String, String>()   // 老书补算的指纹
        val seriesRows = ArrayList<Series>()

        coroutineScope {
            fun resolve(file: FoundFile, seriesId: String?): Deferred<Book> {
                val id = hash(file.uri.toString())
                seen += id
                val old = existing[id]
                val unchanged = old != null && old.lastModified == file.lastModified && old.size == file.size && !rebuildThumbs
                if (unchanged && old!!.fingerprint == null) launch(parseDispatcher) { fingerprints[id] = fingerprintOf(file.uri) }
                return when {
                    !unchanged -> async(parseDispatcher) { parseBook(id, file, seriesId, old, scanTime) }
                    old!!.seriesId == seriesId -> CompletableDeferred(old)
                    else -> CompletableDeferred(old.copy(seriesId = seriesId))
                }
            }

            suspend fun collect(job: Deferred<Book>): Book {
                val book = job.await()
                if (book !== existing[book.id]) pending += book
                book.coverPath?.let { keep += it }
                if (inBatches && pending.size >= BATCH) {
                    dao.saveScanned(pending.toList())
                    pending.clear()
                }
                done++
                // 墨水屏上每变一次字就是一次刷新，进度文本限速
                val now = SystemClock.uptimeMillis()
                if (now - lastTick >= PROGRESS_INTERVAL_MS || done == total) {
                    lastTick = now
                    _state.value = ScanState.Running(done, total)
                }
                return book
            }

            val singleJobs = singles.map { resolve(it, null) }
            val seriesJobs = seriesList.map { s ->
                val seriesUri = DocumentsContract.buildDocumentUriUsingTree(root, s.docId).toString()
                val seriesId = hash(seriesUri)
                Triple(s, Series(seriesId, seriesUri, s.name, null), s.books.map { resolve(it, seriesId) })
            }

            singleJobs.forEach { collect(it) }
            for ((found, row, jobs) in seriesJobs) {
                val books = jobs.map { collect(it) }
                val cover = found.cover?.let { seriesCover(row.id, it) }
                    ?: books.sortedWith(compareBy(order) { it.title }).firstNotNullOfOrNull { it.coverPath }
                seriesRows += row.copy(coverPath = cover)
            }
        }

        // 3. 收尾：写完剩下的书、消失的书（改名 / 移动过的把阅读状态接到新文件上）、重建 Series、清理孤儿封面
        val removed = existing.keys - seen
        dao.finishScan(removed.toList(), seriesRows, pending, fingerprints)
        seriesRows.mapNotNullTo(keep) { it.coverPath }
        coverDir.listFiles()?.forEach { if (it.path !in keep && !it.name.startsWith(".")) it.delete() }
        thumbVersionMarker.createNewFile()
    }

    private suspend fun restoreBackup(root: Uri) {
        runCatching {
            val json = LibraryFiles.read(context, root, Backup.FILE_NAME) ?: return
            val backup = Backup.parse(json)
            dao.restore(backup)
            Log.i(TAG, "restored backup: ${backup.books.size} books, ${backup.highlights.size} highlights")
        }.onFailure {
            // 读不懂的备份挪到一边，别让之后的新备份把它盖掉
            Log.w(TAG, "backup unreadable", it)
            runCatching {
                LibraryFiles.find(context, root, Backup.FILE_NAME)
                    ?.let { f -> DocumentsContract.renameDocument(context.contentResolver, f, "MoanBackup-${System.currentTimeMillis()}.json") }
            }
        }
    }

    private fun fingerprintOf(uri: Uri): String = runCatching { openZip(context, uri).use { it.fingerprint() } }.getOrDefault("")

    private fun collectSeries(root: Uri, dirId: String, into: FoundSeries, topLevel: Boolean) {
        listChildren(root, dirId) { docId, name, mime, modified, size ->
            when {
                name.isHidden() -> {}
                mime == Document.MIME_TYPE_DIR -> collectSeries(root, docId, into, topLevel = false)
                name.isEpub() ->
                    into.books += FoundFile(DocumentsContract.buildDocumentUriUsingTree(root, docId), name, modified, size)
                topLevel && name.lowercase() in FOLDER_COVERS && into.cover?.name?.lowercase() != FOLDER_COVERS[0] ->
                    into.cover = FoundFile(DocumentsContract.buildDocumentUriUsingTree(root, docId), name, modified, size)
            }
        }
    }

    private inline fun listChildren(
        root: Uri,
        parentId: String,
        block: (docId: String, name: String, mime: String, lastModified: Long, size: Long) -> Unit,
    ) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(root, parentId)
        val cursor = context.contentResolver.query(children, PROJECTION, null, null, null)
            ?: throw IllegalStateException("query returned null: $children")
        cursor.use {
            while (it.moveToNext()) {
                block(it.getString(0), it.getString(1) ?: continue, it.getString(2) ?: "", it.getLong(3), it.getLong(4))
            }
        }
    }

    private fun parseBook(id: String, file: FoundFile, seriesId: String?, old: Book?, scanTime: Long): Book {
        var meta: EpubMeta? = null
        var coverPath: String? = null
        var fingerprint = ""
        try {
            openZip(context, file.uri).use { zip ->
                fingerprint = zip.fingerprint()
                meta = EpubMetaParser.parse(zip)
                val entry = meta?.coverEntry?.let(zip.entries::get)
                if (entry != null) {
                    val out = bookCoverFile(id, file.lastModified)
                    if (writeThumbnail(zip.readBytes(entry, MAX_COVER_BYTES), out)) coverPath = out.path
                }
            }
        } catch (e: Exception) {
            // 坏文件照样上架（文件名做书名），打开时再报错
            Log.w(TAG, "parse failed: ${file.name}", e)
        }
        if (coverPath == null) bookCoverFile(id, file.lastModified).delete()
        return Book(
            id = id,
            fileUri = file.uri.toString(),
            seriesId = seriesId,
            title = meta?.title ?: file.name.substringBeforeLast('.'),
            author = meta?.author,
            fileName = file.name,
            kind = old?.kind ?: BookKind.TEXT,   // 漫画判定在 M3
            kindOverride = old?.kindOverride,
            coverPath = coverPath,
            lastModified = file.lastModified,
            size = file.size,
            locatorJson = old?.locatorJson,
            pageIndex = old?.pageIndex,
            pageCount = null,
            lastOpenedAt = old?.lastOpenedAt,
            progress = old?.progress,
            addedAt = if (old != null) old.addedAt else scanTime,   // 原地换了内容的书不算新加入
            fingerprint = fingerprint,
        )
    }

    private fun seriesCover(seriesId: String, file: FoundFile): String? {
        // 文件名带版本和 lastModified：没变就复用，变了旧文件在收尾时被清理
        val out = File(coverDir, "s_v${THUMB_VERSION}_${seriesId}_${file.lastModified}.jpg")
        if (out.exists()) return out.path
        return try {
            val bytes = context.contentResolver.openInputStream(file.uri)!!.use { it.readBytes() }
            if (writeThumbnail(bytes, out)) out.path else null
        } catch (e: Exception) {
            Log.w(TAG, "series cover failed: ${file.name}", e)
            null
        }
    }

    /** 文件名带版本和 lastModified：图变了路径就变，Coil 按路径判等，否则当前屏不会换新图。 */
    private fun bookCoverFile(bookId: String, lastModified: Long) = File(coverDir, "b_v${THUMB_VERSION}_${bookId}_$lastModified.jpg")

    /**
     * 封面缩略图按 Kaleido 彩色墨水屏「印」出来，而不是存一张原图让显示时再缩：
     * 1. 保持原书比例（太瘦长 / 太扁的才裁），缩到书架上封面的实际像素宽——显示时 1:1 贴上去，不再二次重采样，笔画最实；
     * 2. 保留彩色（用户 2026-10-28 明确要彩色，不做灰度），饱和度略抬——彩膜把颜色压灰，原样存会发闷；
     * 3. 固定一条 γ=0.85 的曲线抬中间调，补回彩膜吃掉的亮度；黑还是黑、白还是白。
     *    试过按每张图的亮度分位自动色阶：白字不到 0.5% 像素的深色封面会被整张拉亮 1.5 倍，变成另一张图，撤了。
     */
    private fun writeThumbnail(bytes: ByteArray, out: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        val tw = thumbWidth
        val ratio = (bounds.outHeight.toFloat() / bounds.outWidth).coerceIn(MIN_COVER_RATIO, MAX_COVER_RATIO)
        val th = (tw * ratio).roundToInt()
        // 采样到仍不小于目标的最大倍率，再双线性缩放一次；一步到位的缩放比例最多 2×，不会混叠
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= tw && bounds.outHeight / (sample * 2) >= th) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return false
        val scale = max(tw.toFloat() / decoded.width, th.toFloat() / decoded.height)
        val sw = (decoded.width * scale).roundToInt().coerceAtLeast(tw)
        val sh = (decoded.height * scale).roundToInt().coerceAtLeast(th)
        val scaled = Bitmap.createScaledBitmap(decoded, sw, sh, true).also { if (it !== decoded) decoded.recycle() }
        val thumb = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        Canvas(thumb).drawBitmap(scaled, -((sw - tw) / 2).toFloat(), -((sh - th) / 2).toFloat(), INK_PAINT)
        scaled.recycle()
        lift(thumb)
        // 先写临时文件再改名：写到一半进程被杀，留下的半张图不会被当成现成的封面一直复用（临时文件在收尾时清掉）
        val tmp = File(out.path + ".tmp")
        val written = tmp.outputStream().use { thumb.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        thumb.recycle()
        return written && tmp.renameTo(out)
    }

    /** 原地套 γ 曲线（三通道同一条，色相不变）。 */
    private fun lift(bmp: Bitmap) {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val c = px[i]
            px[i] = (0xFF shl 24) or (GAMMA_LUT[(c shr 16) and 0xFF] shl 16) or (GAMMA_LUT[(c shr 8) and 0xFF] shl 8) or GAMMA_LUT[c and 0xFF]
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun String.isEpub() = endsWith(".epub", ignoreCase = true)

    /** 点开头的文件 / 目录一律不看：macOS 拷贝带来的 `._xxx.epub` 伴生文件、`.Trashes` 等，不是书。 */
    private fun String.isHidden() = startsWith(".")

    private fun hash(s: String): String = shortId(s)

    private companion object {
        const val TAG = "LibraryScanner"
        const val BATCH = 20
        const val PARSE_PARALLELISM = 4
        const val WALK_PARALLELISM = 8
        const val PROGRESS_INTERVAL_MS = 300L
        const val THUMB_VERSION = 8   // 1 = 320px 宽原图；2 = 灰度（撤）；3/4 = 自动色阶（撤）；5 = 书架实际像素、彩色、饱和度 1.25、γ0.85；8 = 原书比例，不再统一裁 2:3（7 = 加后仰 5° 透视，撤了）
        const val GAMMA = 0.85f
        val GAMMA_LUT = IntArray(256) { ((it / 255f).pow(GAMMA) * 255f).roundToInt() }
        const val SATURATION = 1.25f
        val INK_PAINT = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(SATURATION) })
        }
        const val MAX_COVER_BYTES = 30L * 1024 * 1024
        val FOLDER_COVERS = listOf("cover.jpg", "cover.png")
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_SIZE,
        )
    }
}
