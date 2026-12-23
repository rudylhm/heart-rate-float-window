package com.heartrateflowwindow.history

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 心率历史存储:单表 `hr_samples(ts, bpm)`。
 * - ts = 30 秒窗口的**起始**时刻(epoch millis),bpm = 该窗口内的平均心率
 * - 一个窗口覆盖 [ts, ts + 30_000)
 *
 * 用系统自带的 SQLite(不引 Room):本机内存吃紧,Room 需要额外引入 KSP 注解处理,
 * 收益不足以抵消编译期的内存与版本对齐成本。
 */
class HrHistoryStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE $TABLE (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "$COL_TS INTEGER NOT NULL, " +
                "$COL_BPM INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX idx_${TABLE}_ts ON $TABLE($COL_TS)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
        onCreate(db)
    }

    /** 写入一条采样 */
    fun insert(ts: Long, bpm: Int) {
        val cv = ContentValues().apply {
            put(COL_TS, ts)
            put(COL_BPM, bpm)
        }
        writableDatabase.insert(TABLE, null, cv)
    }

    /**
     * 读取 [fromMs, toMs] 区间内的采样点(按时间升序)。
     * 流式返回:调用方消费完之前游标保持打开,不会把整段历史一次性装进内存。
     */
    fun samplesIn(fromMs: Long, toMs: Long): Sequence<HrSample> = sequence {
        val cursor = readableDatabase.rawQuery(
            "SELECT $COL_TS, $COL_BPM FROM $TABLE WHERE $COL_TS >= ? AND $COL_TS <= ? ORDER BY $COL_TS",
            arrayOf(fromMs.toString(), toMs.toString())
        )
        try {
            while (cursor.moveToNext()) {
                yield(HrSample(cursor.getLong(0), cursor.getInt(1)))
            }
        } finally {
            cursor.close()
        }
    }

    /** 删除 ts 严格小于 beforeTs 的记录,返回删除条数 */
    fun deleteBefore(beforeTs: Long): Int =
        writableDatabase.delete(TABLE, "$COL_TS < ?", arrayOf(beforeTs.toString()))

    /** 清空全部历史,返回删除条数 */
    fun deleteAll(): Int = writableDatabase.delete(TABLE, null, null)

    /** 历史采样点总数 */
    fun count(): Long =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE", null).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }

    companion object {
        private const val DB_NAME = "hr_history.db"
        private const val DB_VERSION = 1
        private const val TABLE = "hr_samples"
        private const val COL_TS = "ts"
        private const val COL_BPM = "bpm"

        @Volatile
        private var instance: HrHistoryStore? = null

        /** 进程内单例:同一个库文件不要开多个 helper */
        fun get(context: Context): HrHistoryStore =
            instance ?: synchronized(this) {
                instance ?: HrHistoryStore(context).also { instance = it }
            }
    }
}
