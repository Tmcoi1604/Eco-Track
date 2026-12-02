package vn.tupmdd.energytracking

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gửi hàng đợi SQLite lên máy chủ theo batch. Dùng chung cho TrackingService và
 * UploadWorker; khoá [lock] bảo đảm hai nơi không gửi trùng cùng một batch.
 */
object LocationUploader {
    const val PREFS = "eco_track"
    const val PREF_SERVER_URL = "server_url"
    const val PREF_BATCHES = "sent_batches"
    const val PREF_QUEUE = "queued_locations"
    const val PREF_SERVER_STATUS = "server_status"

    data class Result(val sentBatches: Int, val sentSamples: Int, val error: String?) {
        val failed: Boolean get() = error != null
    }

    private val lock = Any()

    /**
     * Gửi các batch đầy đủ [batchSize] mẫu. Khi [flushAll] = true thì gửi hết hàng
     * đợi, kể cả batch cuối chưa đủ (dùng khi quá độ trễ tối đa hoặc khi dừng).
     */
    fun upload(context: Context, batchSize: Int, flushAll: Boolean): Result = synchronized(lock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val database = LocationDatabase.getInstance(context)
        val url = prefs.getString(PREF_SERVER_URL, "")?.trim().orEmpty()
        val size = batchSize.coerceAtLeast(1)

        if (url.isBlank()) {
            return finish(context, Result(0, 0, "Hãy nhập URL máy chủ"))
        }

        var batches = 0
        var samples = 0
        while (true) {
            val queued = database.count()
            if (queued == 0 || (!flushAll && queued < size)) break

            val (json, ids) = database.takeBatch(size)
            if (ids.isEmpty()) break

            val error = post(url, json.toString())
            if (error != null) {
                return finish(context, Result(batches, samples, error))
            }
            database.deleteIds(ids)
            batches++
            samples += ids.size
            prefs.edit().putInt(PREF_BATCHES, prefs.getInt(PREF_BATCHES, 0) + 1).apply()
        }
        return finish(context, Result(batches, samples, null))
    }

    private fun post(url: String, body: String): String? = try {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code in 200..299) null else "Máy chủ trả về lỗi HTTP $code"
        } finally {
            connection.disconnect()
        }
    } catch (exception: Exception) {
        "Gửi thất bại: " + (exception.localizedMessage ?: exception.javaClass.simpleName)
    }

    private fun finish(context: Context, result: Result): Result {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val queued = LocationDatabase.getInstance(context).count()
        val status = when {
            result.error != null -> result.error
            result.sentSamples > 0 -> "Đã gửi ${result.sentSamples} mẫu (${result.sentBatches} batch)"
            else -> null
        }
        prefs.edit().apply {
            putInt(PREF_QUEUE, queued)
            if (status != null) putString(PREF_SERVER_STATUS, status)
        }.apply()
        return result
    }
}
