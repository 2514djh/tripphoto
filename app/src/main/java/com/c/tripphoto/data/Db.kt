package com.c.tripphoto.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 本地摄影知识库（SQLiteOpenHelper 实现，替代 Room 以避开 kapt 在低内存环境卡死的问题）。
 * 表结构与版本化字段（version）保持与原设计一致。
 */
class KnowledgeDb(context: Context) : SQLiteOpenHelper(context, "knowledge.db", null, 3) {

    companion object {
        /** v3 诊断规则表（列序 = RuleRow 字段序，getRules 依赖此顺序，改表必须同步） */
        private const val CREATE_RULES_SQL =
            """CREATE TABLE IF NOT EXISTS rules(
                id TEXT PRIMARY KEY, category TEXT, priority INTEGER, enabled INTEGER,
                fact_key TEXT, op TEXT, threshold TEXT,
                fact_key2 TEXT, op2 TEXT, threshold2 TEXT,
                guide_text TEXT, rx_type TEXT, rx_value TEXT, basis TEXT)"""
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS styles(
                id TEXT PRIMARY KEY, name TEXT, framing TEXT, third TEXT,
                focal TEXT, zoomHint TEXT, position TEXT, params TEXT,
                why TEXT, scene TEXT, version INTEGER,
                zoomRatio REAL, zoomLabel TEXT)"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS filters(
                id TEXT PRIMARY KEY, name TEXT, params TEXT,
                desc TEXT, scene TEXT, version INTEGER)"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS tips(
                id TEXT PRIMARY KEY, text TEXT, version INTEGER)"""
        )
        db.execSQL(CREATE_RULES_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // v2：styles 表新增变焦列，老数据保留并回填
            db.execSQL("ALTER TABLE styles ADD COLUMN zoomRatio REAL DEFAULT 1.0")
            db.execSQL("ALTER TABLE styles ADD COLUMN zoomLabel TEXT DEFAULT '1x'")
            val backfill = mapOf(
                "st1" to Pair(2.0f, "2x"), "st2" to Pair(1.0f, "1x"),
                "st3" to Pair(1.0f, "1x"), "st4" to Pair(3.0f, "3x"),
                "st5" to Pair(1.0f, "1x"), "st6" to Pair(1.0f, "1x"),
                "st7" to Pair(2.0f, "2x"), "st8" to Pair(1.0f, "1x")
            )
            for ((id, z) in backfill) {
                db.execSQL(
                    "UPDATE styles SET zoomRatio=${z.first}, zoomLabel='${z.second}', version=2 WHERE id='$id'"
                )
            }
            // 注意：此处不再 return —— 后续版本迁移要接着往下跑
        }
        if (oldVersion < 3) {
            // v3：新增诊断规则表（老表、老数据一律不动）
            db.execSQL(CREATE_RULES_SQL)
            return
        }
        db.execSQL("DROP TABLE IF EXISTS styles")
        db.execSQL("DROP TABLE IF EXISTS filters")
        db.execSQL("DROP TABLE IF EXISTS tips")
        db.execSQL("DROP TABLE IF EXISTS rules")
        onCreate(db)
    }

    fun styleCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM styles", null).use {
            return if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    fun getStyles(): List<StyleRow> {
        val out = mutableListOf<StyleRow>()
        readableDatabase.rawQuery("SELECT * FROM styles", null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StyleRow(
                        c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                        c.getString(4), c.getString(5), c.getString(6), c.getString(7),
                        c.getString(8), c.getString(9), c.getInt(10),
                        c.getFloat(11), c.getString(12)
                    )
                )
            }
        }
        return out
    }

    fun getFilters(): List<FilterRow> {
        val out = mutableListOf<FilterRow>()
        readableDatabase.rawQuery("SELECT * FROM filters", null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    FilterRow(
                        c.getString(0), c.getString(1), c.getString(2),
                        c.getString(3), c.getString(4), c.getInt(5)
                    )
                )
            }
        }
        return out
    }

    fun getTips(): List<TipRow> {
        val out = mutableListOf<TipRow>()
        readableDatabase.rawQuery("SELECT * FROM tips", null).use { c ->
            while (c.moveToNext()) {
                out.add(TipRow(c.getString(0), c.getString(1), c.getInt(2)))
            }
        }
        return out
    }

    // ---------- v3：诊断规则 ----------

    fun ruleCount(): Int {
        return try {
            readableDatabase.rawQuery("SELECT COUNT(*) FROM rules", null).use {
                if (it.moveToFirst()) it.getInt(0) else 0
            }
        } catch (e: Exception) {
            0 // 表不存在（极旧库异常态）按未播种处理
        }
    }

    fun getRules(): List<RuleRow> {
        val out = mutableListOf<RuleRow>()
        try {
            readableDatabase.rawQuery("SELECT * FROM rules", null).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        RuleRow(
                            c.getString(0) ?: "", c.getString(1) ?: "",
                            c.getInt(2), c.getInt(3),
                            c.getString(4) ?: "", c.getString(5) ?: "", c.getString(6) ?: "",
                            c.getString(7), c.getString(8), c.getString(9),
                            c.getString(10) ?: "", c.getString(11), c.getString(12),
                            c.getString(13) ?: ""
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // 规则表异常时返回空：诊断引擎静默停用，v1/v2 主流程不受影响
        }
        return out
    }

    fun insertRules(list: List<RuleRow>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in list) {
                val v = ContentValues().apply {
                    put("id", r.id); put("category", r.category)
                    put("priority", r.priority); put("enabled", r.enabled)
                    put("fact_key", r.factKey); put("op", r.op); put("threshold", r.threshold)
                    if (r.factKey2 != null) put("fact_key2", r.factKey2) else putNull("fact_key2")
                    if (r.op2 != null) put("op2", r.op2) else putNull("op2")
                    if (r.threshold2 != null) put("threshold2", r.threshold2) else putNull("threshold2")
                    put("guide_text", r.guideText)
                    if (r.rxType != null) put("rx_type", r.rxType) else putNull("rx_type")
                    if (r.rxValue != null) put("rx_value", r.rxValue) else putNull("rx_value")
                    put("basis", r.basis)
                }
                db.insertWithOnConflict("rules", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun insertStyles(list: List<StyleRow>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (s in list) {
                val v = ContentValues().apply {
                    put("id", s.id); put("name", s.name); put("framing", s.framing)
                    put("third", s.third); put("focal", s.focal); put("zoomHint", s.zoomHint)
                    put("position", s.position); put("params", s.params); put("why", s.why)
                    put("scene", s.scene); put("version", s.version)
                    put("zoomRatio", s.zoomRatio); put("zoomLabel", s.zoomLabel)
                }
                db.insertWithOnConflict("styles", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun insertFilters(list: List<FilterRow>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (f in list) {
                val v = ContentValues().apply {
                    put("id", f.id); put("name", f.name); put("params", f.params)
                    put("desc", f.desc); put("scene", f.scene); put("version", f.version)
                }
                db.insertWithOnConflict("filters", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun insertTips(list: List<TipRow>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (t in list) {
                val v = ContentValues().apply {
                    put("id", t.id); put("text", t.text); put("version", t.version)
                }
                db.insertWithOnConflict("tips", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

/** 与原 Room Entity 对应的行数据类（字段顺序与建表语句一致） */
data class StyleRow(
    val id: String, val name: String, val framing: String, val third: String,
    val focal: String, val zoomHint: String, val position: String, val params: String,
    val why: String, val scene: String, val version: Int,
    val zoomRatio: Float = 1f, val zoomLabel: String = "1x"
)

data class FilterRow(
    val id: String, val name: String, val params: String,
    val desc: String, val scene: String, val version: Int
)

data class TipRow(val id: String, val text: String, val version: Int)

/** v3 诊断规则行（字段顺序与 rules 建表语句严格一致，getRules 按列序读取） */
data class RuleRow(
    val id: String, val category: String, val priority: Int, val enabled: Int,
    val factKey: String, val op: String, val threshold: String,
    val factKey2: String?, val op2: String?, val threshold2: String?,
    val guideText: String, val rxType: String?, val rxValue: String?,
    val basis: String
)
