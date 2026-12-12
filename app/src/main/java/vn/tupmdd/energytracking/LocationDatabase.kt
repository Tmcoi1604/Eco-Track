package vn.tupmdd.energytracking

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class LocationDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context, "eco_track.db", null, 3) {

    companion object {
        @Volatile
        private var instance: LocationDatabase? = null

        /** Dùng chung một kết nối cho service và WorkManager để tránh khoá SQLite. */
        fun getInstance(context: Context): LocationDatabase =
            instance ?: synchronized(this) {
                instance ?: LocationDatabase(context.applicationContext).also { instance = it }
            }

        /** Cột thêm ở phiên bản 3 (Giai đoạn 3: Fused, thích ứng chuyển động, gzip). */
        private val SESSION_COLUMNS_V3 = listOf(
            "engine TEXT NOT NULL DEFAULT 'platform'",
            "adaptive INTEGER NOT NULL DEFAULT 0",
            "fused_fixes INTEGER NOT NULL DEFAULT 0",
            "fused_active_ms INTEGER NOT NULL DEFAULT 0",
            "stationary_ms INTEGER NOT NULL DEFAULT 0",
            "motion_wakeups INTEGER NOT NULL DEFAULT 0",
            "raw_bytes INTEGER NOT NULL DEFAULT 0"
        )

        private val CREATE_SESSIONS =
            "CREATE TABLE sessions (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "mode TEXT NOT NULL, " +
                "started_at INTEGER NOT NULL, ended_at INTEGER, " +
                "battery_start INTEGER, battery_end INTEGER, " +
                "charge_start_uah INTEGER, charge_end_uah INTEGER, " +
                "fixes INTEGER NOT NULL DEFAULT 0, " +
                "gps_fixes INTEGER NOT NULL DEFAULT 0, " +
                "network_fixes INTEGER NOT NULL DEFAULT 0, " +
                "accuracy_sum REAL NOT NULL DEFAULT 0, " +
                "gps_active_ms INTEGER NOT NULL DEFAULT 0, " +
                "network_active_ms INTEGER NOT NULL DEFAULT 0, " +
                "http_ok INTEGER NOT NULL DEFAULT 0, " +
                "http_fail INTEGER NOT NULL DEFAULT 0, " +
                "bytes_sent INTEGER NOT NULL DEFAULT 0, " +
                "samples_sent INTEGER NOT NULL DEFAULT 0, " +
                "latency_sum_ms INTEGER NOT NULL DEFAULT 0" +
                SESSION_COLUMNS_V3.joinToString("") { ", $it" } + ")"

    }

    /** Một batch lấy ra từ hàng đợi, kèm phiên và thời điểm ghi nhận của từng mẫu. */
    class Batch(
        val json: JSONArray,
        val ids: List<Int>,
        val sessionIds: List<Long?>,
        val capturedAt: List<Long>
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE locations (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "latitude REAL NOT NULL, longitude REAL NOT NULL, " +
                "accuracy REAL NOT NULL, altitude REAL, speed REAL, " +
                "captured_at INTEGER NOT NULL, session_id INTEGER, provider TEXT)"
        )
        db.execSQL(CREATE_SESSIONS)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Giữ lại hàng đợi chưa gửi khi nâng cấp từ phiên bản 1.
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE locations ADD COLUMN session_id INTEGER")
            db.execSQL("ALTER TABLE locations ADD COLUMN provider TEXT")
            db.execSQL(CREATE_SESSIONS) // đã gồm sẵn các cột của phiên bản 3
        } else if (oldVersion < 3) {
            SESSION_COLUMNS_V3.forEach { db.execSQL("ALTER TABLE sessions ADD COLUMN $it") }
        }
    }

    fun addLocation(
        latitude: Double,
        longitude: Double,
        accuracy: Float,
        altitude: Double,
        speed: Float,
        capturedAt: Long,
        sessionId: Long?,
        provider: String?
    ) {
        val values = ContentValues().apply {
            put("latitude", latitude)
            put("longitude", longitude)
            put("accuracy", accuracy)
            put("altitude", altitude)
            put("speed", speed)
            put("captured_at", capturedAt)
            put("session_id", sessionId)
            put("provider", provider)
        }
        writableDatabase.insert("locations", null, values)
    }

    fun count(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM locations", null).use { cursor ->
            cursor.moveToFirst()
            return cursor.getInt(0)
        }
    }

    /** Thời điểm ghi nhận của mẫu cũ nhất đang chờ gửi, hoặc null nếu hàng đợi rỗng. */
    fun oldestCapturedAt(): Long? {
        readableDatabase.rawQuery("SELECT MIN(captured_at) FROM locations", null).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) return null
            return cursor.getLong(0)
        }
    }

    fun takeBatch(limit: Int): Batch {
        val rows = JSONArray()
        val ids = mutableListOf<Int>()
        val sessionIds = mutableListOf<Long?>()
        val captured = mutableListOf<Long>()
        readableDatabase.rawQuery(
            "SELECT l.id, l.latitude, l.longitude, l.accuracy, l.altitude, l.speed, " +
                "l.captured_at, l.session_id, l.provider, s.mode " +
                "FROM locations l LEFT JOIN sessions s ON s.id = l.session_id " +
                "ORDER BY l.id ASC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getInt(0))
                val sessionId = if (cursor.isNull(7)) null else cursor.getLong(7)
                sessionIds.add(sessionId)
                captured.add(cursor.getLong(6))
                rows.put(
                    JSONObject().apply {
                        put("latitude", cursor.getDouble(1))
                        put("longitude", cursor.getDouble(2))
                        put("accuracy", cursor.getDouble(3))
                        put("altitude", cursor.getDouble(4))
                        put("speed", cursor.getDouble(5))
                        put("capturedAt", cursor.getLong(6))
                        if (sessionId != null) put("sessionId", sessionId)
                        if (!cursor.isNull(8)) put("provider", cursor.getString(8))
                        if (!cursor.isNull(9)) put("mode", cursor.getString(9))
                    }
                )
            }
        }
        return Batch(rows, ids, sessionIds, captured)
    }

    fun deleteIds(ids: List<Int>) {
        if (ids.isEmpty()) return
        val placeholders = ids.joinToString(",") { "?" }
        writableDatabase.delete(
            "locations",
            "id IN ($placeholders)",
            ids.map { it.toString() }.toTypedArray()
        )
    }
}
