package com.heartrateflowwindow.history

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 心率历史存储:单表 `hr_samples(ts, bpm)`。
 * - ts = 30 秒窗口的**起始**时刻(epoch millis),bpm = 该窗口内的平均心率
 * - 一个窗口覆盖 [ts, ts + 30_000)
 * - ts 就是主键:同一个窗口只可能有一条记录,重复写入以新值为准
 *
 * 用系统自带的 SQLite(不引 Room):本机内存吃紧,Room 需要额外引入 KSP 注解处理,
 * 收益不足以抵消编译期的内存与版本对齐成本。
 */
class HrHistoryStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        // ts 直接做主键(INTEGER PRIMARY KEY):天然唯一、自带索引,按时间范围查询走主键
        db.execSQL("CREATE TABLE $TABLE ($COL_TS INTEGER PRIMARY KEY, $COL_BPM INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 目前只有 v1。以后升版时在这里按 oldVersion 写**保留数据**的迁移
        // (例如 ALTER TABLE ... ADD COLUMN)。不要 DROP TABLE:这张表是用户唯一的长期记录。
    }

    /** 写入一条采样;ts 重复时以新值为准。返回 false 表示写失败 */
    fun insert(ts: Long, bpm: Int): Boolean {
        val cv = ContentValues().apply {
            put(COL_TS, ts)
            put(COL_BPM, bpm)
        }
        val id = writableDatabase.insertWithOnConflict(TABLE, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return id >= 0
    }

    /**
     * 读取 [fromMs, toMs] 内、bpm >= minBpm 的采样(按时间升序),交给 [block] 处理并返回它的结果。
     *
     * 采样是一条一条从游标里取的,不会把整段历史一次性装进内存。
     * 游标在 [block] 返回或抛异常(包括协程被取消)时都会关闭。
     */
    fun <R> withSamples(fromMs: Long, toMs: Long, minBpm: Int, block: (Sequence<HrSample>) -> R): R =
        readableDatabase.rawQuery(
            "SELECT $COL_TS, $COL_BPM FROM $TABLE " +
                "WHERE $COL_TS >= ? AND $COL_TS <= ? AND $COL_BPM >= ? ORDER BY $COL_TS",
            arrayOf(fromMs.toString(), toMs.toString(), minBpm.toString())
        ).use { cursor ->
            val rows = object : Iterator<HrSample> {
                override fun hasNext(): Boolean = cursor.moveToNext()
                override fun next(): HrSample = HrSample(cursor.getLong(0), cursor.getInt(1))
            }
            block(rows.asSequence())
        }

    /** 删除 ts 严格小于 beforeTs 的记录,返回删除条数 */
    fun deleteBefore(beforeTs: Long): Int =
        writableDatabase.delete(TABLE, "$COL_TS < ?", arrayOf(beforeTs.toString()))

    /** 清空全部历史,返回删除条数 */
    fun deleteAll(): Int = writableDatabase.delete(TABLE, null, null)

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
