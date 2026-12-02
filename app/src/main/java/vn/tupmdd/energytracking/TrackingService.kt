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
import android.content.SharedPreferences
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class TrackingService : Service(), LocationListener {
    companion object {
        const val ACTION_STOP = "vn.tupmdd.energytracking.STOP"
        const val ACTION_UPDATE = "vn.tupmdd.energytracking.UPDATE"
        const val EXTRA_STATUS = "status"
        const val EXTRA_LOCATION = "location"
        const val EXTRA_BATTERY = "battery"
        const val PREF_MODE = "mode"
        const val PREF_IS_TRACKING = "is_tracking"
        const val PREF_STATUS = "last_status"
        const val PREF_LOCATION_TEXT = "last_location_text"
        const val PREF_INTERVAL = "tracking_interval"
        const val PREF_PROVIDER = "tracking_provider"
        const val PREF_BATCH_SIZE = "tracking_batch_size"
        const val PREF_SESSION_ID = "current_session_id"
        const val PREF_BATCHES = LocationUploader.PREF_BATCHES
        const val PREF_QUEUE = LocationUploader.PREF_QUEUE
        const val PREF_SERVER_STATUS = LocationUploader.PREF_SERVER_STATUS
        const val CHANNEL_ID = "eco_track_channel"
        const val NOTIFICATION_ID = 1001
        private const val UPLOAD_FAILURE_BACKOFF_MS = 60_000L
        private const val MIN_NO_FIX_TIMEOUT_MS = 60_000L
    }

    private lateinit var locationManager: LocationManager
    private lateinit var database: LocationDatabase
    private lateinit var prefs: SharedPreferences
    private lateinit var uploadExecutor: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())

    private var policy: TrackingPolicy? = null
    private var batteryPercent = 100
    private var isRunning = false
    private var hasFix = false
    private var lastStatus: String? = null

    /** Phiên đo hiện tại; mỗi phiên chỉ có một chế độ. */
    private var sessionId: Long? = null
    private var sessionMode: String? = null
    private var activeProvider: String? = null
    private var providerSince = 0L

    /** Chỉ truy cập trên uploadExecutor. */
    private var lastUploadFailureAt = 0L

    /** Bật khi nguồn mạng không trả vị trí: dùng GPS cho tới hết phiên theo dõi. */
    private var gpsFallback = false

    private val latencyCheck = Runnable { maybeUpload() }

    private val noFixFallback = Runnable {
        if (isRunning && !hasFix && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            gpsFallback = true
            applyPolicy(forceRestart = true)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val percent = batteryPercentOf(intent) ?: return
            batteryPercent = percent
            sendUpdate { putExtra(EXTRA_BATTERY, batteryText(intent, percent)) }
            // ACTION_BATTERY_CHANGED đến rất thường xuyên: chỉ đăng ký lại vị trí
            // khi ngưỡng pin thực sự đổi (key của policy thay đổi).
            if (isRunning) applyPolicy(forceRestart = false)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREF_MODE && isRunning) applyPolicy(forceRestart = false)
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        database = LocationDatabase.getInstance(this)
        prefs = getSharedPreferences(LocationUploader.PREFS, MODE_PRIVATE)
        uploadExecutor = Executors.newSingleThreadExecutor { Thread(it, "eco-track-upload") }
        createNotificationChannel()

        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(batteryReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(batteryReceiver, filter)
        }
        sticky?.let { batteryPercentOf(it) }?.let { batteryPercent = it }
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTracking()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, createNotification("Đang khởi động theo dõi"))
        if (!isRunning) {
            isRunning = true
            hasFix = false
            gpsFallback = false
            SessionRecorder.closeDangling(this)
            prefs.edit()
                .putBoolean(PREF_IS_TRACKING, true)
                .putInt(PREF_BATCHES, 0)
                .putInt(PREF_QUEUE, database.count())
                .apply()
        }
        applyPolicy(forceRestart = true)
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        locationManager.removeUpdates(this)
        endSession()
        mainHandler.removeCallbacks(latencyCheck)
        mainHandler.removeCallbacks(noFixFallback)
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        prefs.edit().putBoolean(PREF_IS_TRACKING, false).apply()
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: IllegalArgumentException) {
        }
        uploadExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Tính lại policy; chỉ đăng ký lại cập nhật vị trí khi policy thực sự đổi. */
    private fun applyPolicy(forceRestart: Boolean) {
        val mode = prefs.getString(PREF_MODE, TrackingPolicy.MODE_ECO) ?: TrackingPolicy.MODE_ECO
        val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { locationManager.isProviderEnabled(it) }
            .toSet()
        val resolved = TrackingPolicy.resolve(mode, batteryPercent, enabled)
        val next = if (gpsFallback && LocationManager.GPS_PROVIDER in enabled) {
            resolved.copy(provider = LocationManager.GPS_PROVIDER)
        } else {
            resolved
        }
        // Đổi chế độ giữa chừng: kết thúc phiên đo cũ, mở phiên mới.
        ensureSession(mode)
        val previous = policy
        policy = next
        if (forceRestart || previous == null || previous.key != next.key) {
            restartLocationUpdates(next)
        }
        publishPolicy(next)
    }

    private fun ensureSession(mode: String) {
        if (sessionId != null && sessionMode == mode) return
        endSession()
        val id = SessionRecorder.start(this, mode)
        sessionId = id
        sessionMode = mode
        prefs.edit().putLong(PREF_SESSION_ID, id).apply()
    }

    private fun endSession() {
        accountProviderTime()
        sessionId?.let { SessionRecorder.end(this, it) }
        sessionId = null
        sessionMode = null
    }

    /** Cộng thời gian provider hiện tại đã bật vào phiên (để so sánh thời gian bật GPS). */
    private fun accountProviderTime() {
        val id = sessionId
        val provider = activeProvider
        if (id != null && provider != null) {
            SessionRecorder.addProviderTime(this, id, provider, SystemClock.elapsedRealtime() - providerSince)
        }
        activeProvider = null
    }

    private fun restartLocationUpdates(policy: TrackingPolicy) {
        locationManager.removeUpdates(this)
        accountProviderTime()
        mainHandler.removeCallbacks(noFixFallback)
        hasFix = false
        if (!hasLocationPermission()) {
            broadcastStatus("Thiếu quyền truy cập vị trí")
            return
        }
        val provider = policy.provider
        if (provider == null) {
            broadcastStatus("Hãy bật GPS/vị trí trên điện thoại")
            broadcastLocationText("Không có nguồn vị trí nào đang bật")
            return
        }

        try {
            // Chỉ một provider cho mỗi chế độ: không bật song song GPS và network.
            locationManager.requestLocationUpdates(
                provider,
                policy.intervalSeconds * 1000,
                policy.minDistanceMeters,
                this,
                Looper.getMainLooper()
            )
            activeProvider = provider
            providerSince = SystemClock.elapsedRealtime()
            val last = locationManager.getLastKnownLocation(provider)
            if (last != null) {
                broadcastLocation(last, "Vị trí gần nhất")
            } else {
                broadcastLocationText("Đang chờ tín hiệu ${providerLabel(provider)}...")
            }
        } catch (_: SecurityException) {
            broadcastStatus("Không có quyền truy cập vị trí")
            return
        }

        // Nguồn mạng có thể bật nhưng không trả vị trí (không có Wi-Fi/sóng di động):
        // nếu quá lâu chưa có vị trí nào thì chuyển sang GPS.
        if (provider != LocationManager.GPS_PROVIDER) {
            val timeout = maxOf(MIN_NO_FIX_TIMEOUT_MS, policy.intervalSeconds * 2_000)
            mainHandler.postDelayed(noFixFallback, timeout)
        }

        val prefix = if (policy.batteryBand == TrackingPolicy.BatteryBand.CRITICAL) {
            "Pin yếu · "
        } else {
            ""
        }
        broadcastStatus("${prefix}Đang chờ tín hiệu ${providerLabel(provider)}")
    }

    override fun onLocationChanged(location: Location) {
        val current = policy ?: return
        database.addLocation(
            location.latitude,
            location.longitude,
            location.accuracy,
            location.altitude,
            location.speed,
            System.currentTimeMillis(),
            sessionId,
            location.provider
        )
        sessionId?.let { SessionRecorder.recordFix(this, it, location.provider, location.accuracy) }
        if (!hasFix) {
            hasFix = true
            mainHandler.removeCallbacks(noFixFallback)
            val prefix = if (current.batteryBand == TrackingPolicy.BatteryBand.CRITICAL) {
                "Pin yếu · "
            } else {
                ""
            }
            broadcastStatus("${prefix}Đang theo dõi · ${providerLabel(current.provider)}")
        }
        broadcastLocation(location, "Vị trí hiện tại")
        maybeUpload()
    }

    override fun onProviderDisabled(provider: String) {
        if (isRunning) applyPolicy(forceRestart = false)
    }

    override fun onProviderEnabled(provider: String) {
        if (isRunning) applyPolicy(forceRestart = false)
    }

    /**
     * Gửi khi đủ batch hoặc khi mẫu cũ nhất đã chờ quá độ trễ tối đa.
     * Nếu chưa đến lúc thì hẹn giờ kiểm tra lại đúng lúc hết độ trễ, để dữ liệu
     * không bị kẹt khi điện thoại đứng yên và không có vị trí mới.
     */
    private fun maybeUpload() {
        val current = policy ?: return
        if (uploadExecutor.isShutdown) return
        uploadExecutor.execute {
            val queued = database.count()
            val oldest = database.oldestCapturedAt()
            val now = System.currentTimeMillis()
            val latencyExpired = oldest != null && now - oldest >= current.maxLatencyMs

            val inBackoff = now - lastUploadFailureAt < UPLOAD_FAILURE_BACKOFF_MS
            if (queued > 0 && inBackoff) {
                // Vừa gửi lỗi: không bật radio thử lại liên tục, WorkManager sẽ gửi khi có mạng.
                prefs.edit().putInt(PREF_QUEUE, queued).apply()
            } else if (queued > 0 && (queued >= current.batchSize || latencyExpired)) {
                val result = LocationUploader.upload(this, current.batchSize, flushAll = latencyExpired)
                if (result.failed) {
                    lastUploadFailureAt = System.currentTimeMillis()
                    UploadWorker.enqueue(this)
                } else {
                    lastUploadFailureAt = 0L
                }
            } else if (queued > 0) {
                prefs.edit()
                    .putInt(PREF_QUEUE, queued)
                    .putString(PREF_SERVER_STATUS, "Đang gom batch: $queued/${current.batchSize} mẫu")
                    .apply()
            }
            scheduleLatencyCheck(current)
        }
    }

    private fun scheduleLatencyCheck(current: TrackingPolicy) {
        val oldest = database.oldestCapturedAt()
        mainHandler.post {
            mainHandler.removeCallbacks(latencyCheck)
            if (oldest != null && isRunning) {
                val delay = (oldest + current.maxLatencyMs - System.currentTimeMillis())
                    .coerceAtLeast(1_000L)
                mainHandler.postDelayed(latencyCheck, delay)
            }
        }
    }

    private fun publishPolicy(policy: TrackingPolicy) {
        prefs.edit()
            .putInt(PREF_INTERVAL, policy.intervalSeconds.toInt())
            .putInt(PREF_BATCH_SIZE, policy.batchSize)
            .putString(PREF_PROVIDER, providerLabel(policy.provider))
            .apply()
    }

    private fun stopTracking() {
        isRunning = false
        locationManager.removeUpdates(this)
        endSession()
        mainHandler.removeCallbacks(latencyCheck)
        mainHandler.removeCallbacks(noFixFallback)
        prefs.edit().putBoolean(PREF_IS_TRACKING, false).apply()
        // Phần còn lại trong hàng đợi được WorkManager gửi nốt khi có mạng.
        if (database.count() > 0) UploadWorker.enqueue(this)
        broadcastStatus("Đã dừng")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun providerLabel(provider: String?): String = when (provider) {
        LocationManager.GPS_PROVIDER -> "GPS"
        LocationManager.NETWORK_PROVIDER -> "mạng (Wi-Fi/cell)"
        null -> "không có"
        else -> provider
    }

    private fun batteryPercentOf(intent: Intent): Int? {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (level >= 0 && scale > 0) level * 100 / scale else null
    }

    private fun batteryText(intent: Intent, percent: Int): String {
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return "Pin: $percent%${if (charging) " · Đang sạc" else ""}"
    }

    private fun sendUpdate(fill: Intent.() -> Unit) {
        sendBroadcast(Intent(ACTION_UPDATE).setPackage(packageName).apply(fill))
    }

    private fun broadcastStatus(status: String) {
        prefs.edit().putString(PREF_STATUS, status).apply()
        sendUpdate { putExtra(EXTRA_STATUS, status) }
        if (status != lastStatus) {
            lastStatus = status
            if (isRunning) updateNotification(status)
        }
    }

    private fun broadcastLocation(location: Location, label: String) {
        broadcastLocationText(
            "$label\nVĩ độ: %.5f\nKinh độ: %.5f\nĐộ chính xác: %.1f m"
                .format(location.latitude, location.longitude, location.accuracy)
        )
    }

    private fun broadcastLocationText(text: String) {
        prefs.edit().putString(PREF_LOCATION_TEXT, text).apply()
        sendUpdate { putExtra(EXTRA_LOCATION, text) }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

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
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "Dừng", stopPending)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, createNotification(text))
    }
}
