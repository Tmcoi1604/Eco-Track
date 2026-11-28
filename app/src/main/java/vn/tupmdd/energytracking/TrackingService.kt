package vn.tupmdd.energytracking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class TrackingService : Service(), LocationListener {
    companion object {
        const val ACTION_STOP = "vn.tupmdd.energytracking.STOP"
        const val ACTION_UPDATE = "vn.tupmdd.energytracking.UPDATE"
        const val EXTRA_STATUS = "status"
        const val EXTRA_LOCATION = "location"
        const val EXTRA_BATCHES = "batches"
        const val EXTRA_QUEUE = "queue"
        const val EXTRA_INTERVAL = "interval"
        const val EXTRA_SERVER_STATUS = "server_status"
        const val PREF_BATCHES = "sent_batches"
        const val PREF_QUEUE = "queued_locations"
        const val PREF_INTERVAL = "tracking_interval"
        const val CHANNEL_ID = "eco_track_channel"
        const val NOTIFICATION_ID = 1001
    }

    private lateinit var locationManager: LocationManager
    private lateinit var database: LocationDatabase
    private var sentBatches = 0
    private var lastSendCheck = 0L
    private var isPaused = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0) {
                val percent = level * 100 / scale
                if (percent <= 15) {
                    isPaused = true
                    broadcastStatus("Đang tạm dừng ở mức pin yếu")
                } else {
                    isPaused = false
                }
                restartLocationUpdates()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        database = LocationDatabase(this)
        createNotificationChannel()

        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(batteryReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(batteryReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTracking()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, createNotification("Đang theo dõi vị trí"))
        restartLocationUpdates()
        return START_STICKY
    }

    override fun onDestroy() {
        locationManager.removeUpdates(this)
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: IllegalArgumentException) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun restartLocationUpdates() {
        locationManager.removeUpdates(this)
        if (!hasLocationPermission()) {
            broadcastStatus("Thiếu quyền truy cập vị trí")
            return
        }

        val batteryStatus = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0) level * 100 / scale else 100

        val mode = getSharedPreferences("eco_track", MODE_PRIVATE)
            .getString("mode", "eco") ?: "eco"

        val (intervalSeconds, minDistance) = when {
            percent <= 15 -> 60L to 150f
            mode == "precision" -> 5L to 5f
            mode == "balanced" -> 15L to 25f
            else -> 30L to 50f
        }

        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        val enabledProviders = providers.filter { locationManager.isProviderEnabled(it) }
        enabledProviders.forEach { provider ->
            try {
                locationManager.requestLocationUpdates(
                    provider,
                    intervalSeconds * 1000,
                    minDistance,
                    this
                )
            } catch (_: SecurityException) {
                broadcastStatus("Không có quyền truy cập vị trí")
            }
        }

        val lastKnownLocation = enabledProviders.mapNotNull { provider ->
            try {
                locationManager.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            }
        }.maxByOrNull { it.time }
        if (lastKnownLocation != null) {
            broadcastLocation(lastKnownLocation, "Vị trí gần nhất")
        } else if (enabledProviders.isEmpty()) {
            broadcastLocationText("Hãy bật dịch vụ vị trí trên điện thoại")
        } else {
            broadcastLocationText("Đang chờ tín hiệu GPS hoặc mạng...")
        }

        broadcastStatus(
            when {
                isPaused -> "Đang tạm dừng ở mức pin yếu"
                enabledProviders.isEmpty() -> "Hãy bật GPS/vị trí trên điện thoại"
                else -> "Đang chờ tín hiệu vị trí"
            }
        )
        broadcastStats(intervalSeconds)
    }

    override fun onLocationChanged(location: Location) {
        if (isPaused) return

        database.addLocation(
            location.latitude,
            location.longitude,
            location.accuracy,
            location.altitude,
            location.speed,
            System.currentTimeMillis()
        )

        broadcastLocation(location, "Vị trí hiện tại")

        val now = System.currentTimeMillis()
        if (now - lastSendCheck >= 10_000) {
            lastSendCheck = now
            sendQueuedBatch()
        }
    }

    private fun sendQueuedBatch() {
        thread(name = "eco-track-upload") {
            val prefs = getSharedPreferences("eco_track", MODE_PRIVATE)
            val mode = prefs.getString("mode", "eco") ?: "eco"
            val batteryStatus = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val percent = if (level >= 0) level * 100 / scale else 100

            val batchSize = if (percent <= 20) 50 else when (mode) {
                "precision" -> 1
                "balanced" -> 10
                else -> 25
            }

            val url = prefs.getString("server_url", "")?.trim().orEmpty()
            if (url.isBlank()) {
                broadcastServerStatus("Hãy nhập URL máy chủ")
                broadcastStats(currentInterval(mode, percent))
                return@thread
            }
            if (database.count() == 0) {
                broadcastServerStatus("Chưa có mẫu vị trí để gửi")
                broadcastStats(currentInterval(mode, percent))
                return@thread
            }

            val (json, ids) = database.takeBatch(batchSize)
            if (ids.isEmpty()) {
                broadcastStats(currentInterval(mode, percent))
                return@thread
            }

            try {
                val connection = URL(url).openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.connectTimeout = 8_000
                    connection.readTimeout = 8_000
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use {
                        it.write(json.toString().toByteArray(Charsets.UTF_8))
                    }
                    val responseCode = connection.responseCode
                    if (responseCode in 200..299) {
                        database.deleteIds(ids)
                        sentBatches++
                        broadcastServerStatus("Đã gửi ${ids.size} mẫu lên máy chủ")
                    } else {
                        broadcastServerStatus("Máy chủ trả về lỗi HTTP $responseCode")
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (exception: Exception) {
                val reason = exception.localizedMessage ?: exception.javaClass.simpleName
                broadcastServerStatus("Gửi thất bại: $reason")
            }
            broadcastStats(currentInterval(mode, percent))
        }
    }

    private fun currentInterval(mode: String, percent: Int): Long =
        if (percent <= 15) 60 else when (mode) {
            "precision" -> 5
            "balanced" -> 15
            else -> 30
        }

    private fun broadcastStats(intervalSeconds: Long) {
        val queueCount = database.count()
        getSharedPreferences("eco_track", MODE_PRIVATE).edit()
            .putInt(PREF_INTERVAL, intervalSeconds.toInt())
            .putInt(PREF_BATCHES, sentBatches)
            .putInt(PREF_QUEUE, queueCount)
            .apply()

        val update = Intent(ACTION_UPDATE).setPackage(packageName).apply {
            putExtra(EXTRA_BATCHES, sentBatches)
            putExtra(EXTRA_QUEUE, queueCount)
            putExtra(EXTRA_INTERVAL, intervalSeconds)
        }
        sendBroadcast(update)
    }

    private fun broadcastStatus(status: String) {
        val update = Intent(ACTION_UPDATE).setPackage(packageName).apply {
            putExtra(EXTRA_STATUS, status)
        }
        sendBroadcast(update)
        updateNotification(status)
    }

    private fun broadcastServerStatus(status: String) {
        val update = Intent(ACTION_UPDATE).setPackage(packageName).apply {
            putExtra(EXTRA_SERVER_STATUS, status)
        }
        sendBroadcast(update)
    }

    private fun broadcastLocation(location: Location, label: String) {
        broadcastLocationText(
            "$label\nVĩ độ: %.5f\nKinh độ: %.5f\nĐộ chính xác: %.1f m"
                .format(location.latitude, location.longitude, location.accuracy)
        )
    }

    private fun broadcastLocationText(text: String) {
        val update = Intent(ACTION_UPDATE).setPackage(packageName).apply {
            putExtra(EXTRA_LOCATION, text)
        }
        sendBroadcast(update)
    }

    private fun stopTracking() {
        locationManager.removeUpdates(this)
        broadcastStatus("Đã dừng")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun hasLocationPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_description)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun createNotification(text: String): Notification {
        val stopIntent = Intent(this, TrackingService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val launchIntent = Intent(this, MainActivity::class.java)
        val launchPending = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Eco Track")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(launchPending)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "Dừng", stopPending)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, createNotification(text))
    }
}
