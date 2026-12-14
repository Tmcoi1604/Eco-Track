package vn.tupmdd.energytracking

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.io.ByteArrayOutputStream
import java.net.URL
import java.util.zip.GZIPOutputStream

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
    const val PREF_DEVICE_ID = "device_id"

    /** Mã ngẫu nhiên của máy, để máy chủ phân biệt phiên của các điện thoại khác nhau. */
    fun deviceId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(PREF_DEVICE_ID, null)?.let { return it }
        val id = java.util.UUID.randomUUID().toString().substring(0, 8)
        prefs.edit().putString(PREF_DEVICE_ID, id).apply()
        return id
    }

    /**
     * [retryable] = false khi lỗi không tự hết nếu chỉ thử lại (URL trống/sai, máy chủ trả 4xx):
     * khi đó không thử lại định kỳ mà chờ người dùng sửa URL, tránh bật radio vô ích.
     */
    data class Result(
        val sentBatches: Int,
        val sentSamples: Int,
        val error: String?,
        val retryable: Boolean = true
    ) {
        val failed: Boolean get() = error != null
    }

    private class PostError(val message: String, val retryable: Boolean)

    private val lock = Any()

    /**
     * Loại mạng đang dùng: [SessionRecorder.NETWORK_WIFI] (Wi-Fi/Ethernet, rẻ về năng lượng),
     * [SessionRecorder.NETWORK_CELLULAR] (radio di động, tốn "đuôi" năng lượng sau mỗi lần gửi),
     * "other", hoặc null khi không có mạng.
     */
    fun currentNetwork(context: Context): String? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> SessionRecorder.NETWORK_WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> SessionRecorder.NETWORK_CELLULAR
            else -> "other"
        }
    }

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
            return finish(context, Result(0, 0, "Hãy nhập URL máy chủ", retryable = false))
        }
        val validUrl = runCatching { URL(url) }.getOrNull()
            ?.takeIf { it.protocol == "http" || it.protocol == "https" }
        if (validUrl == null || validUrl.host.isNullOrBlank()) {
            return finish(context, Result(0, 0, "URL máy chủ không hợp lệ", retryable = false))
        }

        val network = currentNetwork(context)
        var batches = 0
        var samples = 0
        while (true) {
            val queued = database.count()
            if (queued == 0 || (!flushAll && queued < size)) break

            val batch = database.takeBatch(size)
            if (batch.ids.isEmpty()) break

            val raw = batch.json.toString().toByteArray(Charsets.UTF_8)
            // Nén gzip: JSON vị trí lặp lại nhiều tên trường nên nén rất tốt, giảm byte qua radio.
            val body = gzip(raw)
            val error = post(validUrl, body, deviceId(context))
            SessionRecorder.recordUpload(
                context, batch, bytes = body.size.toLong(), rawBytes = raw.size.toLong(),
                ok = error == null, sentAt = System.currentTimeMillis(), network = network
            )
            if (error != null) {
                return finish(context, Result(batches, samples, error.message, error.retryable))
            }
            database.deleteIds(batch.ids)
            batches++
            samples += batch.ids.size
            prefs.edit().putInt(PREF_BATCHES, prefs.getInt(PREF_BATCHES, 0) + 1).apply()
        }
        return finish(context, Result(batches, samples, null))
    }

    private fun post(url: URL, body: ByteArray, deviceId: String): PostError? = try {
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Content-Encoding", "gzip")
            connection.setRequestProperty("X-Device-Id", deviceId)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            when (code) {
                in 200..299 -> null
                // 4xx (trừ 408/429) là lỗi cấu hình, thử lại cũng không hết.
                408, 429 -> PostError("Máy chủ trả về lỗi HTTP $code", retryable = true)
                in 400..499 -> PostError("Máy chủ trả về lỗi HTTP $code, kiểm tra URL", retryable = false)
                else -> PostError("Máy chủ trả về lỗi HTTP $code", retryable = true)
            }
        } finally {
            connection.disconnect()
        }
    } catch (exception: java.net.UnknownServiceException) {
        // Network security config chặn HTTP thường (bản release): thử lại cũng không qua.
        PostError("Máy chủ phải dùng HTTPS (HTTP thường bị chặn)", retryable = false)
    } catch (exception: java.io.IOException) {
        // Máy chủ tắt, sai địa chỉ, mất kết nối giữa chừng: câu báo ngắn, dễ đọc.
        PostError("Gửi thất bại: không kết nối được máy chủ", retryable = true)
    } catch (exception: Exception) {
        PostError(
            "Gửi thất bại: " + (exception.localizedMessage ?: exception.javaClass.simpleName),
            retryable = true
        )
    }

    private fun gzip(data: ByteArray): ByteArray {
        val output = ByteArrayOutputStream(data.size / 2 + 32)
        GZIPOutputStream(output).use { it.write(data) }
        return output.toByteArray()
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
