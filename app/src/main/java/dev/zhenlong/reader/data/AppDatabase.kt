package dev.zhenlong.reader.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {
    @Query("SELECT * FROM Book")
    fun observeBooks(): Flow<List<Book>>

    @Query("SELECT * FROM Series")
    fun observeSeries(): Flow<List<Series>>

    @Query("SELECT * FROM Book")
    suspend fun allBooks(): List<Book>

    /** 读过的书：书架按它排序、画进度条。lastOpenedAt 每翻一页都会更新，所以就是「最近读过」的顺序。 */
    @Query("SELECT id, seriesId, lastOpenedAt, progress FROM Book WHERE lastOpenedAt IS NOT NULL")
    fun observeReadStates(): Flow<List<ReadState>>

    @Query("SELECT * FROM Book WHERE id = :id")
    suspend fun book(id: String): Book?

    /** 两种阅读器都同时写 locatorJson 和 pageIndex（章节序号）：切换模式后能从差不多的位置接着读。 */
    // progress 传 null = 这次算不出来，保留上次的值
    @Query("UPDATE Book SET locatorJson = :locatorJson, pageIndex = :pageIndex, lastOpenedAt = :now, progress = COALESCE(:progress, progress) WHERE id = :id")
    suspend fun saveLocator(id: String, locatorJson: String, pageIndex: Int?, now: Long, progress: Float?)

    @Query("UPDATE Book SET pageIndex = :pageIndex, pageCount = :pageCount, locatorJson = :locatorJson, lastOpenedAt = :now, progress = COALESCE(:progress, progress) WHERE id = :id")
    suspend fun saveMangaProgress(id: String, pageIndex: Int, pageCount: Int, locatorJson: String, now: Long, progress: Float?)

    @Query("UPDATE Book SET kind = :kind WHERE id = :id")
    suspend fun saveKind(id: String, kind: BookKind)

    @Query("UPDATE Book SET kindOverride = :kind WHERE id = :id")
    suspend fun saveKindOverride(id: String, kind: BookKind?)

    @Upsert
    suspend fun upsertBooks(books: List<Book>)

    /** 扫描结果落库。扫描期间用户可能正在读书：阅读状态以库里当前的为准，不用扫描开始时读到的旧值盖回去。 */
    @Transaction
    suspend fun saveScanned(books: List<Book>) {
        for (batch in books.chunked(500)) {
            val current = booksByIds(batch.map { it.id }).associateBy { it.id }
            upsertBooks(batch.map { it.withReadStateOf(current[it.id]) })
        }
    }

    @Upsert
    suspend fun upsertSeries(series: List<Series>)

    @Query("DELETE FROM Book WHERE id IN (:ids)")
    suspend fun deleteBooks(ids: List<String>)

    @Query("DELETE FROM Series")
    suspend fun clearSeries()

    @Query("DELETE FROM Series WHERE id = :id")
    suspend fun deleteSeries(id: String)

    @Query("SELECT * FROM ShelfMark")
    fun observeShelfMarks(): Flow<List<ShelfMark>>

    @Upsert
    suspend fun upsertShelfMark(mark: ShelfMark)

    @Query("DELETE FROM ShelfMark WHERE `key` IN (:keys)")
    suspend fun deleteShelfMarks(keys: List<String>)

    @Query("UPDATE Book SET addedAt = :now WHERE id = :id")
    suspend fun saveAddedAt(id: String, now: Long)

    /** 加回书架：去掉移出记录，并算作刚加入（排到前面）。 */
    @Transaction
    suspend fun returnToShelf(bookId: String, seriesId: String?, now: Long) {
        deleteShelfMarks(listOfNotNull(bookId, seriesId))
        saveAddedAt(bookId, now)
    }

    /** 从书库文件夹里删掉之后：书、套、置顶 / 移出记录一起清掉。划线照旧保留。 */
    @Transaction
    suspend fun forgetDeleted(bookIds: List<String>, seriesId: String?) {
        bookIds.chunked(500).forEach { deleteBooks(it) }
        if (seriesId != null) deleteSeries(seriesId)
        (bookIds + listOfNotNull(seriesId)).chunked(500).forEach { deleteShelfMarks(it) }
    }

    /** 阅读时长：同一本书同一天累加。 */
    @Query("INSERT INTO ReadingDay (bookId, day, seconds) VALUES (:bookId, :day, :seconds) ON CONFLICT(bookId, day) DO UPDATE SET seconds = seconds + excluded.seconds")
    suspend fun addReading(bookId: String, day: Long, seconds: Int)

    /** 全部阅读时长记录（一本书一天一行）：设置里的统计页、书架长按菜单、导出文本都从它算。只在停表时变。 */
    @Query("SELECT * FROM ReadingDay")
    fun observeReadingDays(): Flow<List<ReadingDay>>

    @Query("DELETE FROM Book")
    suspend fun clearBooks()

    /**
     * 扫描收尾：先写下最后一批书 [scanned] 和老书补算的指纹（只改那一列，不整行写回）；消失的书挪进 [LostBook]，整表替换 Series（Series 无用户状态，可整体重建），
     * 再给消失的书在现有的书里找同一本，找到就把阅读状态接过去。一个事务：中途被杀不会只做一半。
     */
    @Transaction
    suspend fun finishScan(removedBookIds: List<String>, series: List<Series>, scanned: List<Book>, fingerprints: Map<String, String>) {
        saveScanned(scanned)
        saveFingerprints(fingerprints)
        for (ids in removedBookIds.chunked(500)) {
            upsertLost(booksByIds(ids).map { it.toLost() })
            deleteBooks(ids)
        }
        clearSeries()
        upsertSeries(series)
        val lost = lostBooks()
        if (lost.isEmpty()) return
        val removed = removedBookIds.toHashSet()
        val seriesIds = series.mapTo(HashSet()) { it.id }
        for ((from, to) in matchLost(lost, allBooks())) adopt(from, to, justMoved = from.id in removed, seriesIds)
    }

    /** 把 [from] 的阅读状态接到 [to] 上。两边都读过：进度取最近读的那份，划线和时长合在一起。 */
    private suspend fun adopt(from: LostBook, to: Book, justMoved: Boolean, seriesIds: kotlin.collections.Set<String>) {
        if (from.lastOpenedAt != null && from.lastOpenedAt > (to.lastOpenedAt ?: Long.MIN_VALUE)) {
            saveReadState(to.id, from.kind, from.kindOverride, from.locatorJson, from.pageIndex, from.pageCount, from.lastOpenedAt, from.progress)
        }
        if (justMoved) restoreAddedAt(to.id, from.addedAt)   // 只是换了地方，不算新加入
        if (from.id != to.id) {
            moveHighlights(from.id, to.id)
            readingDaysOf(from.id).forEach { addReading(to.id, it.day, it.seconds) }
            deleteReadingDays(from.id)
            moveShelfMark(from.id, to.id)
        }
        // 整个文件夹改了名：套的置顶 / 移出也跟过去
        if (from.seriesId != null && to.seriesId != null && from.seriesId != to.seriesId && from.seriesId !in seriesIds) moveShelfMark(from.seriesId, to.seriesId)
        deleteLost(from.id)
    }

    @Query("SELECT * FROM LostBook")
    suspend fun lostBooks(): List<LostBook>

    @Upsert
    suspend fun upsertLost(books: List<LostBook>)

    @Query("DELETE FROM LostBook WHERE id = :id")
    suspend fun deleteLost(id: String)

    @Query(
        "UPDATE Book SET kind = :kind, kindOverride = :kindOverride, locatorJson = :locatorJson, pageIndex = :pageIndex, pageCount = :pageCount, " +
            "lastOpenedAt = :lastOpenedAt, progress = :progress WHERE id = :id",
    )
    suspend fun saveReadState(id: String, kind: BookKind, kindOverride: BookKind?, locatorJson: String?, pageIndex: Int?, pageCount: Int?, lastOpenedAt: Long, progress: Float?)

    @Query("UPDATE Book SET addedAt = :addedAt WHERE id = :id")
    suspend fun restoreAddedAt(id: String, addedAt: Long?)

    @Query("UPDATE Highlight SET bookId = :to WHERE bookId = :from")
    suspend fun moveHighlights(from: String, to: String)

    @Query("SELECT * FROM ReadingDay WHERE bookId = :bookId")
    suspend fun readingDaysOf(bookId: String): List<ReadingDay>

    @Query("DELETE FROM ReadingDay WHERE bookId = :bookId")
    suspend fun deleteReadingDays(bookId: String)

    @Query("UPDATE OR REPLACE ShelfMark SET `key` = :to WHERE `key` = :from")
    suspend fun moveShelfMark(from: String, to: String)

    @Query("UPDATE Book SET fingerprint = :fingerprint WHERE id = :id")
    suspend fun saveFingerprint(id: String, fingerprint: String)

    @Transaction
    suspend fun saveFingerprints(byId: Map<String, String>) = byId.forEach { (id, f) -> saveFingerprint(id, f) }

    /** 有没有书还没算过内容指纹（升级后第一次启动）。 */
    @Query("SELECT EXISTS (SELECT 1 FROM Book WHERE fingerprint IS NULL)")
    suspend fun fingerprintsMissing(): Boolean

    /** 一点阅读记录都没有：只有这时才从备份恢复。 */
    @Query(
        "SELECT NOT EXISTS (SELECT 1 FROM Book WHERE lastOpenedAt IS NOT NULL) AND NOT EXISTS (SELECT 1 FROM Highlight) AND " +
            "NOT EXISTS (SELECT 1 FROM ReadingDay) AND NOT EXISTS (SELECT 1 FROM ShelfMark) AND NOT EXISTS (SELECT 1 FROM LostBook)",
    )
    suspend fun hasNoUserState(): Boolean

    @Query("SELECT * FROM ShelfMark")
    suspend fun shelfMarks(): List<ShelfMark>

    @Query("SELECT * FROM ReadingDay")
    suspend fun readingDays(): List<ReadingDay>

    @Query("SELECT * FROM Highlight ORDER BY createdAt")
    suspend fun allHighlights(): List<Highlight>

    @Transaction
    suspend fun backup(): Backup = Backup.of(allBooks(), lostBooks(), allHighlights(), readingDays(), shelfMarks())

    @Transaction
    suspend fun restore(backup: Backup) {
        upsertLost(backup.books)
        backup.highlights.forEach { insertHighlight(it) }
        backup.days.forEach { addReading(it.bookId, it.day, it.seconds) }
        backup.marks.forEach { upsertShelfMark(it) }
    }

    @Query("SELECT * FROM Highlight WHERE bookId = :bookId ORDER BY id")   // 定序：后划的画在上面、长按先命中它
    fun observeHighlights(bookId: String): Flow<List<Highlight>>

    /** 全部划线：导出到书库根目录的文本文件用（[dev.zhenlong.reader.data.HighlightExport]）。只订阅这一张表，翻页写进度不会触发。 */
    @Query("SELECT * FROM Highlight ORDER BY createdAt")
    fun observeAllHighlights(): Flow<List<Highlight>>

    @Query("SELECT * FROM Book WHERE id IN (:ids)")
    suspend fun booksByIds(ids: List<String>): List<Book>

    @Insert
    suspend fun insertHighlight(highlight: Highlight): Long

    @Query("UPDATE Highlight SET color = :color WHERE id = :id")
    suspend fun recolorHighlight(id: Long, color: Int)

    @Query("DELETE FROM Highlight WHERE id = :id")
    suspend fun deleteHighlight(id: Long)

    // 不随书一起删：书从书库里消失（换了目录、暂时拔了卡）再回来时 id 不变，划线还在
    @Transaction
    suspend fun clearAll() {
        clearBooks()
        clearSeries()
    }
}

@Database(entities = [Book::class, Series::class, Highlight::class, ShelfMark::class, ReadingDay::class, LostBook::class], version = 8, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        /** v2：Book 加 progress 列。只能加列不能重建：Book 里有阅读进度，不能靠重扫找回来。 */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Book ADD COLUMN progress REAL")
            }
        }

        /** v3：划线表。 */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `Highlight` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, " +
                        "`document` TEXT NOT NULL, `startOffset` INTEGER NOT NULL, `endOffset` INTEGER NOT NULL, `color` INTEGER NOT NULL, " +
                        "`text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_Highlight_bookId` ON `Highlight` (`bookId`)")
            }
        }

        /** v4：划线记下所在章的标题（导出文本用）。 */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Highlight ADD COLUMN chapterTitle TEXT")
            }
        }

        /** v5：置顶 / 移出书架。 */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `ShelfMark` (`key` TEXT NOT NULL, `pinnedAt` INTEGER, `hidden` INTEGER NOT NULL, PRIMARY KEY(`key`))")
            }
        }

        /** v6：阅读时长（按书、按天）。 */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `ReadingDay` (`bookId` TEXT NOT NULL, `day` INTEGER NOT NULL, `seconds` INTEGER NOT NULL, PRIMARY KEY(`bookId`, `day`))")
            }
        }

        /** v7：加入书架的时间。老书留 null：它们之间的顺序照旧。 */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Book ADD COLUMN addedAt INTEGER")
            }
        }

        /** v8：内容指纹 + 消失的书（改名 / 移动后接回阅读状态）。 */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Book ADD COLUMN fingerprint TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `LostBook` (`id` TEXT NOT NULL, `fingerprint` TEXT, `lastModified` INTEGER NOT NULL, `size` INTEGER NOT NULL, " +
                        "`seriesId` TEXT, `title` TEXT NOT NULL, `kind` TEXT NOT NULL, `kindOverride` TEXT, `locatorJson` TEXT, `pageIndex` INTEGER, " +
                        "`pageCount` INTEGER, `lastOpenedAt` INTEGER, `progress` REAL, `addedAt` INTEGER, PRIMARY KEY(`id`))",
                )
            }
        }

        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "library.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8).build()
    }
}
