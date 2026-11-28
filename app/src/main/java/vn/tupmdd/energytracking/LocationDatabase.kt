package vn.tupmdd.energytracking

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class LocationDatabase(context: Context) :
    SQLiteOpenHelper(context, "eco_track.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE locations (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "latitude REAL NOT NULL, longitude REAL NOT NULL, " +
                "accuracy REAL NOT NULL, altitude REAL, speed REAL, " +
                "captured_at INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS locations")
        onCreate(db)
    }

    fun addLocation(
        latitude: Double,
        longitude: Double,
        accuracy: Float,
        altitude: Double,
        speed: Float,
        capturedAt: Long
    ) {
        val values = ContentValues().apply {
            put("latitude", latitude)
            put("longitude", longitude)
            put("accuracy", accuracy)
            put("altitude", altitude)
            put("speed", speed)
            put("captured_at", capturedAt)
        }
        writableDatabase.insert("locations", null, values)
    }

    fun count(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM locations", null).use { cursor ->
            cursor.moveToFirst()
            return cursor.getInt(0)
        }
    }

    fun takeBatch(limit: Int): Pair<JSONArray, List<Int>> {
        val rows = JSONArray()
        val ids = mutableListOf<Int>()
        readableDatabase.rawQuery(
            "SELECT id, latitude, longitude, accuracy, altitude, speed, captured_at " +
                "FROM locations ORDER BY id ASC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getInt(0)
                ids.add(id)
                rows.put(
                    JSONObject().apply {
                        put("latitude", cursor.getDouble(1))
                        put("longitude", cursor.getDouble(2))
                        put("accuracy", cursor.getDouble(3))
                        put("altitude", cursor.getDouble(4))
                        put("speed", cursor.getDouble(5))
                        put("capturedAt", cursor.getLong(6))
                    }
                )
            }
        }
        return rows to ids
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
