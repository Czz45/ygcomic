package com.yg.comic.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.max

/**
 * 阅读 / 播放活动中心：
 * - 阅读与播放历史：小说、漫画、听书、音乐、番剧、短剧统一一份表；
 * - 分作品时长：只在真正阅读或收听 / 播放时由调用方累计，暂停、后台静止不计数；
 * - 按天 × 作品汇总：供年度热力图、类型分布、作品排行榜使用。
 *
 * 独立小库（ygcomic_activity.db），不改主库表结构，升级零风险。
 */
enum class ActivityKind(val label: String) {
    NOVEL("小说"),
    COMIC("漫画"),
    AUDIOBOOK("听书"),
    ANIME("番剧"),
    MUSIC("音乐"),
    SHORT_DRAMA("短剧");

    companion object {
        fun from(name: String?): ActivityKind =
            entries.firstOrNull { it.name == name } ?: COMIC
    }
}

/** 一部作品（或一首歌）的统一历史与时长记录。 */
data class ActivityWork(
    val workKey: String,
    val kind: ActivityKind,
    val title: String,
    val subtitle: String = "",
    val cover: String? = null,
    val progressText: String = "",
    /** 回跳路由：reader:<bookId> / anime:<showKey> / music */
    val route: String = "",
    val lastAt: Long = 0L,
    val totalMs: Long = 0L,
    val openCount: Int = 0,
)

data class DailyActivity(
    val day: String,
    val workKey: String,
    val kind: ActivityKind,
    val ms: Long,
)

data class ReadingSnapshot(
    val works: List<ActivityWork> = emptyList(),
    val daily: List<DailyActivity> = emptyList(),
) {
    val totalMs: Long get() = works.sumOf { it.totalMs }
    val today: LocalDate get() = LocalDate.now()
    val todayKey: String get() = today.toString()

    fun msOn(date: LocalDate): Long = daily.sumOf { if (it.day == date.toString()) it.ms else 0L }

    fun msOn(day: String): Long = daily.sumOf { if (it.day == day) it.ms else 0L }

    fun kindMs(kind: ActivityKind): Long = works.sumOf { if (it.kind == kind) it.totalMs else 0L }

    fun kindWorks(kind: ActivityKind): Int = works.count { it.kind == kind }

    fun dailyByKind(day: String): Map<ActivityKind, Long> =
        daily.asSequence().filter { it.day == day }.groupBy { it.kind }.mapValues { e -> e.value.sumOf { it.ms } }

    /** 连续记录天数：从今天往前数；今天还没记录时从昨天开始数，避免早上打开就显示中断。 */
    val streakDays: Int
        get() {
            val activeDays = daily.asSequence().filter { it.ms > 0 }.map { runCatching { LocalDate.parse(it.day) }.getOrNull() }.filterNotNull().toHashSet()
            var cursor = today
            if (!activeDays.contains(cursor)) cursor = cursor.minusDays(1)
            var count = 0
            while (activeDays.contains(cursor)) {
                count++
                cursor = cursor.minusDays(1)
            }
            return count
        }

    val last7Days: List<Pair<LocalDate, Long>>
        get() = (6 downTo 0).map { back -> LocalDate.now().minusDays(back.toLong()).let { it to msOn(it) } }
}

class ReadingActivityStore private constructor(context: Context) {

    companion object {
        @Volatile
        private var INSTANCE: ReadingActivityStore? = null

        fun get(context: Context): ReadingActivityStore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: ReadingActivityStore(context.applicationContext).also { INSTANCE = it }
            }
    }

    private class Helper(context: Context) : SQLiteOpenHelper(context, "ygcomic_activity.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE activity_works(" +
                    "workKey TEXT PRIMARY KEY," +
                    "kind TEXT NOT NULL," +
                    "title TEXT NOT NULL," +
                    "subtitle TEXT NOT NULL DEFAULT ''," +
                    "cover TEXT," +
                    "progressText TEXT NOT NULL DEFAULT ''," +
                    "route TEXT NOT NULL DEFAULT ''," +
                    "lastAt INTEGER NOT NULL DEFAULT 0," +
                    "totalMs INTEGER NOT NULL DEFAULT 0," +
                    "openCount INTEGER NOT NULL DEFAULT 0)"
            )
            db.execSQL("CREATE INDEX idx_activity_last ON activity_works(lastAt)")
            db.execSQL(
                "CREATE TABLE activity_daily(" +
                    "day TEXT NOT NULL," +
                    "workKey TEXT NOT NULL," +
                    "kind TEXT NOT NULL," +
                    "ms INTEGER NOT NULL DEFAULT 0," +
                    "PRIMARY KEY(day, workKey))"
            )
            db.execSQL("CREATE INDEX idx_activity_daily_kind ON activity_daily(kind)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private val helper = Helper(context)
    private val lock = Any()
    private val _snapshot = MutableStateFlow(ReadingSnapshot())
    val snapshot: StateFlow<ReadingSnapshot> = _snapshot.asStateFlow()

    init {
        synchronized(lock) {
            _snapshot.value = loadSnapshot()
        }
    }

    private fun loadSnapshot(): ReadingSnapshot {
        val db = helper.readableDatabase
        val works = ArrayList<ActivityWork>()
        db.rawQuery(
            "SELECT workKey,kind,title,subtitle,cover,progressText,route,lastAt,totalMs,openCount " +
                "FROM activity_works ORDER BY lastAt DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                works.add(
                    ActivityWork(
                        workKey = c.getString(0),
                        kind = ActivityKind.from(c.getString(1)),
                        title = c.getString(2),
                        subtitle = c.getString(3) ?: "",
                        cover = c.getString(4),
                        progressText = c.getString(5) ?: "",
                        route = c.getString(6) ?: "",
                        lastAt = c.getLong(7),
                        totalMs = c.getLong(8),
                        openCount = c.getInt(9),
                    )
                )
            }
        }
        val daily = ArrayList<DailyActivity>()
        db.rawQuery(
            "SELECT day,workKey,kind,ms FROM activity_daily ORDER BY day ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                daily.add(
                    DailyActivity(
                        day = c.getString(0),
                        workKey = c.getString(1),
                        kind = ActivityKind.from(c.getString(2)),
                        ms = c.getLong(3),
                    )
                )
            }
        }
        return ReadingSnapshot(works, daily)
    }

    /** 只刷新作品元信息与最近时间，不增加打开次数。 */
    fun touch(work: ActivityWork, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        if (work.workKey.isBlank() || work.title.isBlank()) return
        writeWorkMeta(work, now, countOpen = false)
        _snapshot.value = loadSnapshot()
    }

    /** 打开一部作品 / 开始一轮播放：写入历史并累加打开次数。 */
    fun recordOpen(work: ActivityWork, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        if (work.workKey.isBlank() || work.title.isBlank()) return
        writeWorkMeta(work, now, countOpen = true)
        _snapshot.value = loadSnapshot()
    }

    /** 把一段真实活跃时长记到作品与当天热力图上。 */
    fun addActiveTime(work: ActivityWork, deltaMs: Long, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        if (deltaMs <= 0L || work.workKey.isBlank() || work.title.isBlank()) return
        val db = helper.writableDatabase
        val day = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        db.beginTransaction()
        try {
            writeWorkMeta(work, now, countOpen = false, db = db)
            db.execSQL(
                "UPDATE activity_works SET totalMs = totalMs + ? WHERE workKey = ?",
                arrayOf<Any>(deltaMs, work.workKey),
            )
            val statement = db.compileStatement("UPDATE activity_daily SET ms = ms + ? WHERE day = ? AND workKey = ?")
            val updated = try {
                statement.bindLong(1, deltaMs)
                statement.bindString(2, day)
                statement.bindString(3, work.workKey)
                statement.executeUpdateDelete()
            } finally {
                statement.close()
            }
            if (updated == 0) {
                db.execSQL(
                    "INSERT INTO activity_daily(day,workKey,kind,ms) VALUES(?,?,?,?)",
                    arrayOf<Any>(day, work.workKey, work.kind.name, deltaMs),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _snapshot.value = loadSnapshot()
    }

    private fun writeWorkMeta(
        work: ActivityWork,
        now: Long,
        countOpen: Boolean,
        db: SQLiteDatabase = helper.writableDatabase,
    ) {
        val values = ContentValues().apply {
            put("kind", work.kind.name)
            put("title", work.title)
            put("subtitle", work.subtitle)
            if (work.cover.isNullOrBlank()) putNull("cover") else put("cover", work.cover)
            put("progressText", work.progressText)
            put("route", work.route)
            put("lastAt", now)
        }
        val updated = db.update("activity_works", values, "workKey = ?", arrayOf(work.workKey))
        if (updated == 0) {
            values.put("workKey", work.workKey)
            values.put("totalMs", 0L)
            values.put("openCount", if (countOpen) 1 else 0)
            db.insertWithOnConflict("activity_works", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        } else if (countOpen) {
            db.execSQL(
                "UPDATE activity_works SET openCount = openCount + 1 WHERE workKey = ?",
                arrayOf<Any>(work.workKey),
            )
        }
    }

    /** 清空历史与统计（保留数据库结构），给设置页或后续管理入口使用。 */
    fun clearAll() = synchronized(lock) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("activity_works", null, null)
            db.delete("activity_daily", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _snapshot.value = loadSnapshot()
    }
}

/** 统一时长文案：列表与卡片共用。 */
fun formatActivityDuration(ms: Long): String {
    val safe = max(0L, ms)
    if (safe < 60_000L) {
        val seconds = (safe / 1000L).coerceAtLeast(if (safe > 0L) 1L else 0L)
        return if (seconds <= 0L) "0 分钟" else "${seconds} 秒"
    }
    val totalMinutes = safe / 60_000L
    if (totalMinutes < 60L) return "${totalMinutes} 分钟"
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return if (minutes == 0L) "${hours} 小时" else "${hours} 小时 ${minutes} 分"
}

fun formatActivityDurationShort(ms: Long): String {
    val safe = max(0L, ms)
    if (safe < 60_000L) return "${(safe / 1000L).coerceAtLeast(if (safe > 0L) 1L else 0L)}s"
    val totalMinutes = safe / 60_000L
    if (totalMinutes < 60L) return "${totalMinutes}m"
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return if (minutes == 0L) "${hours}h" else "${hours}h${minutes}m"
}

/** 热力图强度分档（0~4）：按当前可见范围内的单日峰值分四档，至少按 1 分钟起步。 */
fun heatmapLevel(ms: Long, maxMs: Long): Int {
    if (ms <= 0L) return 0
    val peak = max(60_000L, maxMs)
    return when {
        ms >= peak -> 4
        ms >= peak * 3L / 4L -> 3
        ms >= peak / 2L -> 2
        else -> 1
    }
}

/** 距离今天多少天（用于按天分组标题）。 */
fun daysSince(date: LocalDate, today: LocalDate = LocalDate.now()): Long =
    ChronoUnit.DAYS.between(date, today)