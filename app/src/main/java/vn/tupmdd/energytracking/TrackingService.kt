package vn.tupmdd.energytracking

import android.app.AlarmManager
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
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.PowerManager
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

class TrackingService : Service() {
    companion object {
        const val ACTION_STOP = "vn.tupmdd.energytracking.STOP"
        const val ACTION_UPDATE = "vn.tupmdd.energytracking.UPDATE"
        const val EXTRA_STATUS = "status"
        const val EXTRA_LOCATION = "location"
        const val EXTRA_BATTERY = "battery"
        const val PREF_MODE = "mode"
        const val PREF_ENGINE = "engine"
        const val PREF_ADAPTIVE = "adaptive_motion"
        const val PREF_DEMO = "demo_mode"
        const val PREF_DEMO_REPLAY = "demo_replay"
        const val PREF_IS_TRACKING = "is_tracking"
        const val PREF_STATUS = "last_status"
        const val PREF_LOCATION_TEXT = "last_location_text"
        const val PREF_INTERVAL = "tracking_interval"
        const val PREF_PROVIDER = "tracking_provider"
        const val PREF_BATCH_SIZE = "tracking_batch_size"
        const val PREF_STATIONARY = "tracking_stationary"
        const val PREF_SESSION_ID = "current_session_id"
        const val PREF_MAX_LATENCY_S = "tracking_max_latency_s"
        const val PREF_LAST_LAT = "last_fix_lat"
        const val PREF_LAST_LON = "last_fix_lon"
        const val PREF_LAST_ACCURACY = "last_fix_accuracy"
        const val PREF_LAST_FIX_AT = "last_fix_at"
        const val PREF_BATCHES = LocationUploader.PREF_BATCHES
        const val PREF_QUEUE = LocationUploader.PREF_QUEUE
        const val PREF_SERVER_STATUS = LocationUploader.PREF_SERVER_STATUS
        const val CHANNEL_ID = "eco_track_channel"
        const val NOTIFICATION_ID = 1001
        /** Gửi lỗi: chờ 1, 2, 4, 8 lần mốc ban đầu (Timings.minRetryBackoffMs), tối đa 15 phút. */
        /** Lỗi cấu hình (URL trống/sai): không tự thử lại, chờ người dùng sửa URL. */
        private const val WAIT_FOR_CONFIG = Long.MAX_VALUE
        /** Sau khi người dùng gõ URL, chờ một chút rồi mới thử gửi (không gửi theo từng phím). */
        private const val URL_EDIT_DEBOUNCE_MS = 3_000L
        /** Hẹn giờ dài hơn mức này thì đặt thêm alarm, để vẫn gửi đúng hạn khi máy vào Doze. */
        private const val ALARM_MIN_DELAY_MS = 15_000L
        /** Giữ CPU thức tối đa chừng này cho một lần gửi (gồm cả timeout HTTP). */
        private const val UPLOAD_WAKELOCK_MS = 30_000L

        /** Ghi mốc "còn hoạt động" của phiên tối đa mỗi phút một lần. */
        private const val CHECKPOINT_INTERVAL_MS = 60_000L

        /** Không ra khỏi bán kính này trong Timings.stationaryAfterMs thì coi là đứng yên. */
        const val STATIONARY_RADIUS_M = 50f
    }

    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager
    private lateinit var database: LocationDatabase
    private lateinit var prefs: SharedPreferences
    private lateinit var uploadExecutor: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())

    private var engine: LocationEngine? = null
    private var requestedEngine: String? = null
    private var policy: TrackingPolicy? = null
    private var batteryPercent = 100
    private var isRunning = false
    private var hasFix = false
    private var lastStatus: String? = null

    /** Phiên đo hiện tại; mỗi phiên chỉ có một bộ cấu hình (chế độ, engine, thích ứng). */
    private var sessionId: Long? = null
    private var sessionKey: String? = null
    private var activeSource: String? = null
    private var sourceSince = 0L

    /** Chỉ truy cập trên uploadExecutor. */
    private var consecutiveFailures = 0
    /** Không thử gửi trước thời điểm này; [WAIT_FOR_CONFIG] = chờ người dùng sửa URL. Chỉ trên uploadExecutor. */
    private var nextRetryAt = 0L

    /** Mốc ghi "phiên còn hoạt động" gần nhất (để đóng đúng phiên bị hệ thống tắt). */
    private var lastCheckpointAt = 0L
    /** Đang cắm sạc: năng lượng lấy từ bộ sạc nên gửi ngay, không cần gom batch. */
    @Volatile private var plugged = false
    /** Hàng đợi đến hạn gửi nhưng không có mạng: chờ mạng thay vì hẹn giờ thử lại. Chỉ trên uploadExecutor. */
    private var waitingForNetwork = false
    private lateinit var connectivity: ConnectivityManager
    private lateinit var alarmManager: AlarmManager
    private lateinit var uploadWakeLock: PowerManager.WakeLock

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Có mạng trở lại: gửi phần đang chờ ngay, không đợi tới lần hẹn giờ kế tiếp.
            mainHandler.post { if (isRunning) maybeUpload() }
        }
    }
    private var checkpointBattery = -1

    /** Bật khi nguồn rẻ không trả vị trí: dùng nguồn chính xác hơn cho tới hết phiên. */
    private var boostSource = false

    // Thích ứng theo chuyển động.
    private var adaptive = false
    private var isStationary = false
    private var stationarySince = 0L
    private var anchor: Location? = null
    private var lastMoveAt = 0L
    private var significantMotion: Sensor? = null

    private val latencyCheck = Runnable { maybeUpload() }

    private val noFixFallback = Runnable {
        if (isRunning && !hasFix) {
            boostSource = true
            applyPolicy(forceRestart = true)
        }
    }

    private val stationaryCheck = Runnable { checkStationary() }

    private val motionListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            // Cảm biến significant motion là loại "một lần": tự huỷ sau khi kích hoạt.
            mainHandler.post {
                if (isRunning && isStationary) {
                    anchor = null
                    lastMoveAt = System.currentTimeMillis()
                    exitStationary(countWakeup = true)
                }
            }
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val percent = batteryPercentOf(intent) ?: return
            batteryPercent = percent
            val nowPlugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (nowPlugged != plugged) {
                plugged = nowPlugged
                if (isRunning && nowPlugged) {
                    // Cắm sạc giữa phiên: số liệu pin của phiên không còn dùng được để so sánh.
                    sessionId?.let { SessionRecorder.markCharging(this@TrackingService, it) }
                    maybeUpload()
                }
            }
            sendUpdate { putExtra(EXTRA_BATTERY, batteryText(intent, percent)) }
            if (isRunning && percent != checkpointBattery) checkpointSession(force = true)
            // ACTION_BATTERY_CHANGED đến rất thường xuyên: chỉ đăng ký lại vị trí
            // khi ngưỡng pin thực sự đổi (key của policy thay đổi).
            if (isRunning) applyPolicy(forceRestart = false)
        }
    }

    private val providersReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (isRunning) applyPolicy(forceRestart = false)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!isRunning) return@OnSharedPreferenceChangeListener
        if (key == PREF_MODE || key == PREF_ENGINE || key == PREF_ADAPTIVE || key == PREF_DEMO || key == PREF_DEMO_REPLAY) {
            applyPolicy(forceRestart = false)
        } else if (key == LocationUploader.PREF_SERVER_URL && !uploadExecutor.isShutdown) {
            // URL đổi: bỏ trạng thái chờ/backoff, thử gửi lại sau khi người dùng gõ xong.
            uploadExecutor.execute {
                consecutiveFailures = 0
                nextRetryAt = 0L
            }
            mainHandler.removeCallbacks(latencyCheck)
            mainHandler.postDelayed(latencyCheck, URL_EDIT_DEBOUNCE_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        significantMotion = sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
        database = LocationDatabase.getInstance(this)
        prefs = getSharedPreferences(LocationUploader.PREFS, MODE_PRIVATE)
        uploadExecutor = Executors.newSingleThreadExecutor { Thread(it, "eco-track-upload") }
        createNotificationChannel()

        connectivity = getSystemService(ConnectivityManager::class.java)
        alarmManager = getSystemService(AlarmManager::class.java)
        uploadWakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EcoTrack:upload")
            .apply { setReferenceCounted(false) }
        val sticky = registerLocalReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        sticky?.let { batteryPercentOf(it) }?.let { batteryPercent = it }
        plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        connectivity.registerDefaultNetworkCallback(networkCallback)
        registerLocalReceiver(providersReceiver, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION))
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
            boostSource = false
            isStationary = false
            anchor = null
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
        engine?.stop()
        endSession()
        cancelTimers()
        sensorManager.cancelTriggerSensor(motionListener, significantMotion)
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        prefs.edit().putBoolean(PREF_IS_TRACKING, false).apply()
        try {
            connectivity.unregisterNetworkCallback(networkCallback)
        } catch (_: IllegalArgumentException) {
        }
        cancelFlushAlarm()
        for (receiver in listOf(batteryReceiver, providersReceiver)) {
            try {
                unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
            }
        }
        uploadExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Tính lại cấu hình; chỉ đăng ký lại vị trí khi cấu hình thực sự đổi. */
    private fun applyPolicy(forceRestart: Boolean) {
        val mode = prefs.getString(PREF_MODE, TrackingPolicy.MODE_ECO) ?: TrackingPolicy.MODE_ECO
        // Tuyến mô phỏng chỉ có hiệu lực khi đang bật chế độ demo.
        val wantedEngine = if (demoMode() && prefs.getBoolean(PREF_DEMO_REPLAY, false)) {
            LocationEngine.REPLAY
        } else {
            prefs.getString(PREF_ENGINE, LocationEngine.PLATFORM) ?: LocationEngine.PLATFORM
        }
        // Chế độ Chi tiết là mốc so sánh (baseline) nên không bao giờ thích ứng.
        val wantAdaptive = prefs.getBoolean(PREF_ADAPTIVE, true) && mode != TrackingPolicy.MODE_PRECISION

        var restart = forceRestart
        if (engine == null || requestedEngine != wantedEngine) {
            engine?.stop()
            accountSourceTime()
            engine = LocationEngine.create(this, wantedEngine)
            requestedEngine = wantedEngine
            boostSource = false
            restart = true
        }
        val currentEngine = engine ?: return

        if (adaptive != wantAdaptive) {
            if (!wantAdaptive && isStationary) exitStationary(countWakeup = false, reapply = false)
            adaptive = wantAdaptive
            mainHandler.removeCallbacks(stationaryCheck)
            if (adaptive) scheduleStationaryCheck()
        }

        // Đổi cấu hình thí nghiệm giữa chừng (kể cả ngưỡng pin): kết thúc phiên đo cũ, mở
        // phiên mới. Phiên mới bắt đầu lại từ nguồn đúng cấu hình: bỏ trạng thái "nâng nguồn"
        // của phiên trước, nếu không phiên "Tiết kiệm · Platform" có thể chạy GPS mà vẫn mang
        // nhãn nguồn mạng. Nguồn rẻ vẫn không có vị trí thì bộ hẹn giờ sẽ nâng lại.
        val band = TrackingPolicy.bandOf(batteryPercent)
        val demo = demoMode()
        if (ensureSession(mode, currentEngine.id, adaptive, band, demo)) {
            boostSource = false
            // Mốc thời gian đứng yên có thể đổi (bật/tắt chế độ demo): hẹn lại lần kiểm tra.
            if (adaptive) scheduleStationaryCheck()
        }

        val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { locationManager.isProviderEnabled(it) }
            .toSet()
        var next = TrackingPolicy.resolve(mode, batteryPercent, enabled, demo)
        if (isStationary) next = next.stationaryVariant(enabled)
        if (boostSource) {
            next = if (currentEngine.id == LocationEngine.FUSED) {
                next.copy(priority = TrackingPolicy.Priority.HIGH_ACCURACY)
            } else if (LocationManager.GPS_PROVIDER in enabled) {
                next.copy(provider = LocationManager.GPS_PROVIDER)
            } else {
                next
            }
        }

        val previous = policy
        policy = next
        if (restart || previous == null || previous.key != next.key) {
            restartLocationUpdates(next)
        }
        publishPolicy(next)
    }

    /** Trả về true nếu vừa mở phiên mới. */
    private fun ensureSession(
        mode: String,
        engineId: String,
        adaptive: Boolean,
        band: TrackingPolicy.BatteryBand,
        demo: Boolean
    ): Boolean {
        val key = "$mode|$engineId|$adaptive|$band|$demo"
        if (sessionId != null && sessionKey == key) return false
        endSession()
        val id = SessionRecorder.start(this, mode, engineId, adaptive, band, demo)
        sessionId = id
        sessionKey = key
        val now = System.currentTimeMillis()
        lastCheckpointAt = now
        checkpointBattery = batteryPercent
        if (isStationary) stationarySince = now
        prefs.edit().putLong(PREF_SESSION_ID, id).apply()
        return true
    }

    /** Ghi mốc hoạt động của phiên, tối đa mỗi phút một lần (trừ khi mức pin đổi). */
    private fun checkpointSession(force: Boolean = false) {
        val id = sessionId ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastCheckpointAt < CHECKPOINT_INTERVAL_MS) return
        lastCheckpointAt = now
        checkpointBattery = batteryPercent
        SessionRecorder.checkpoint(this, id)
    }

    private fun endSession() {
        // Nguồn vị trí có thể vẫn bật sang phiên sau (ví dụ chỉ đổi công tắc thích ứng):
        // chốt thời gian cho phiên này nhưng giữ nguồn để phiên sau tiếp tục tính.
        accountSourceTime(keepSource = true)
        val id = sessionId
        if (id != null && isStationary) {
            val now = System.currentTimeMillis()
            SessionRecorder.addStationaryTime(this, id, now - stationarySince)
            stationarySince = now
        }
        id?.let { SessionRecorder.end(this, it) }
        sessionId = null
        sessionKey = null
    }

    /** Cộng thời gian nguồn vị trí hiện tại đã bật vào phiên (để so sánh thời gian bật GPS). */
    private fun accountSourceTime(keepSource: Boolean = false) {
        val id = sessionId
        val source = activeSource
        val now = SystemClock.elapsedRealtime()
        if (id != null && source != null) {
            SessionRecorder.addProviderTime(this, id, source, now - sourceSince)
        }
        if (keepSource) sourceSince = now else activeSource = null
    }

    private fun restartLocationUpdates(policy: TrackingPolicy) {
        val currentEngine = engine ?: return
        currentEngine.stop()
        accountSourceTime()
        mainHandler.removeCallbacks(noFixFallback)
        hasFix = false
        if (!hasLocationPermission()) {
            broadcastStatus("Thiếu quyền truy cập vị trí")
            return
        }

        val source = try {
            currentEngine.start(policy, ::onNewLocation)
        } catch (_: SecurityException) {
            broadcastStatus("Không có quyền truy cập vị trí")
            return
        }
        if (source == null) {
            broadcastStatus("Hãy bật GPS/vị trí trên điện thoại")
            broadcastLocationText("Không có nguồn vị trí nào đang bật")
            return
        }
        activeSource = source
        sourceSince = SystemClock.elapsedRealtime()

        val last = try {
            currentEngine.lastKnown(policy)
        } catch (_: SecurityException) {
            null
        }
        if (last != null) {
            broadcastLocation(last, "Vị trí gần nhất")
        } else {
            broadcastLocationText("Đang chờ tín hiệu ${sourceLabel(policy)}...")
        }

        // Nguồn rẻ có thể bật nhưng không trả vị trí (không có Wi-Fi/sóng di động):
        // nếu quá lâu chưa có vị trí nào thì chuyển sang nguồn chính xác hơn.
        val cheapSource = if (currentEngine.id == LocationEngine.FUSED) {
            policy.priority != TrackingPolicy.Priority.HIGH_ACCURACY
        } else {
            policy.provider != LocationManager.GPS_PROVIDER
        }
        if (cheapSource && !boostSource) {
            // Fused có thể gom vị trí tới maxUpdateDelay rồi mới giao: chờ thêm khoảng đó.
            val batchWait = if (currentEngine.id == LocationEngine.FUSED) policy.maxUpdateDelayMs + 15_000 else 0L
            val timeout = maxOf(policy.timings.noFixTimeoutMs, policy.intervalSeconds * 2_000, batchWait)
            mainHandler.postDelayed(noFixFallback, timeout)
        }

        broadcastStatus(
            if (policy.stationary) {
                "Đứng yên · kiểm tra mỗi ${durationText(policy.intervalSeconds)}"
            } else {
                "${statusPrefix(policy)}Đang chờ tín hiệu ${sourceLabel(policy)}"
            }
        )
    }

    private fun onNewLocation(location: Location) {
        val current = policy ?: return
        val capturedAt = capturedAtOf(location)
        // Vẫn tính là một lần lấy vị trí (tốn năng lượng định vị) dù có gửi hay không.
        sessionId?.let { SessionRecorder.recordFix(this, it, location.provider, location.accuracy) }
        checkpointSession()
        if (!hasFix) {
            hasFix = true
            mainHandler.removeCallbacks(noFixFallback)
            if (!current.stationary) {
                broadcastStatus("${statusPrefix(current)}Đang theo dõi · ${sourceLabel(current)}")
            }
        }
        broadcastLocation(location, "Vị trí hiện tại")

        val wasStationary = isStationary
        updateMotion(location, capturedAt) // ra khỏi bán kính thì thoát trạng thái đứng yên
        if (wasStationary && isStationary) {
            // Vị trí "nhịp tim" khi đứng yên chỉ dùng để phát hiện di chuyển: vẫn ở trong
            // bán kính nên không xếp hàng gửi, tránh bật radio chỉ để gửi lại cùng một chỗ.
            return
        }
        // Quỹ đạo giữ lại riêng (hàng đợi bị xoá sau khi gửi) để vẽ bản đồ phiên.
        sessionId?.let {
            database.addTrackPoint(it, location.latitude, location.longitude, location.accuracy, capturedAt)
        }
        database.addLocation(
            location.latitude,
            location.longitude,
            location.accuracy,
            location.altitude,
            location.speed,
            capturedAt,
            sessionId,
            location.provider
        )
        maybeUpload()
    }

    /**
     * Thời điểm vị trí được đo. Fused Location có thể gom nhiều vị trí rồi giao trễ
     * (setMaxUpdateDelayMillis), nên phải dùng location.time thay vì lúc nhận callback,
     * nếu không độ trễ và thời gian đứng yên sẽ bị tính sai.
     */
    private fun capturedAtOf(location: Location): Long {
        val now = System.currentTimeMillis()
        return location.time.takeIf { it in (now - 24 * 3_600_000L)..(now + 60_000L) } ?: now
    }

    // ---------------------------------------------------------------------------------
    // Thích ứng theo chuyển động: đứng yên quá STATIONARY_AFTER_MS thì giảm lấy mẫu xuống
    // 5 phút/lần bằng nguồn rẻ nhất; di chuyển trở lại (vị trí ra khỏi bán kính hoặc cảm
    // biến significant motion kích hoạt) thì quay về cấu hình bình thường.
    // ---------------------------------------------------------------------------------

    private fun updateMotion(location: Location, capturedAt: Long) {
        if (!adaptive) return
        val now = capturedAt
        val current = anchor
        if (current == null) {
            anchor = location
            lastMoveAt = now
            scheduleStationaryCheck()
            return
        }
        val radius = maxOf(STATIONARY_RADIUS_M, location.accuracy)
        if (current.distanceTo(location) > radius) {
            anchor = location
            lastMoveAt = now
            if (isStationary) exitStationary(countWakeup = true) else scheduleStationaryCheck()
        }
    }

    private fun scheduleStationaryCheck() {
        mainHandler.removeCallbacks(stationaryCheck)
        if (!adaptive || isStationary || anchor == null) return
        val delay = (lastMoveAt + stationaryAfterMs() - System.currentTimeMillis()).coerceAtLeast(1_000L)
        mainHandler.postDelayed(stationaryCheck, delay)
    }

    private fun checkStationary() {
        if (!isRunning || !adaptive || isStationary || anchor == null) return
        if (System.currentTimeMillis() - lastMoveAt >= stationaryAfterMs()) {
            enterStationary()
        } else {
            scheduleStationaryCheck()
        }
    }

    private fun stationaryAfterMs(): Long = TrackingPolicy.timingsOf(demoMode()).stationaryAfterMs

    private fun demoMode(): Boolean = prefs.getBoolean(PREF_DEMO, false)

    private fun enterStationary() {
        isStationary = true
        stationarySince = System.currentTimeMillis()
        significantMotion?.let { sensorManager.requestTriggerSensor(motionListener, it) }
        prefs.edit().putBoolean(PREF_STATIONARY, true).apply()
        applyPolicy(forceRestart = false)
    }

    private fun exitStationary(countWakeup: Boolean, reapply: Boolean = true) {
        if (!isStationary) return
        val id = sessionId
        if (id != null) {
            SessionRecorder.addStationaryTime(this, id, System.currentTimeMillis() - stationarySince)
            if (countWakeup) SessionRecorder.recordMotionWakeup(this, id)
        }
        isStationary = false
        sensorManager.cancelTriggerSensor(motionListener, significantMotion)
        prefs.edit().putBoolean(PREF_STATIONARY, false).apply()
        if (reapply) {
            applyPolicy(forceRestart = false)
            scheduleStationaryCheck()
        }
    }

    // ---------------------------------------------------------------------------------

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
            // Đang sạc: không cần tiết kiệm radio, gửi ngay để giảm độ trễ.
            val flushNow = latencyExpired || plugged
            val due = queued > 0 && (flushNow || queued >= current.batchSize)
            val network = LocationUploader.currentNetwork(this)
            waitingForNetwork = due && network == null

            if (waitingForNetwork) {
                // Không có mạng: không thử gửi (chắc chắn lỗi, tốn CPU). NetworkCallback và
                // WorkManager sẽ gửi ngay khi có mạng trở lại.
                prefs.edit()
                    .putInt(PREF_QUEUE, queued)
                    .putString(PREF_SERVER_STATUS, "Không có mạng · $queued mẫu sẽ gửi khi có mạng")
                    .apply()
                UploadWorker.enqueue(this)
            } else if (due && now < nextRetryAt) {
                // Đang chờ sau lỗi: không bật radio thử lại, WorkManager gửi khi có mạng.
                prefs.edit().putInt(PREF_QUEUE, queued).apply()
            } else if (due) {
                // Giữ CPU thức trong lúc gửi: màn hình tắt thì CPU có thể ngủ giữa chừng request.
                uploadWakeLock.acquire(UPLOAD_WAKELOCK_MS)
                val result = try {
                    LocationUploader.upload(this, current.batchSize, flushAll = flushNow)
                } finally {
                    if (uploadWakeLock.isHeld) uploadWakeLock.release()
                }
                when {
                    !result.failed -> {
                        consecutiveFailures = 0
                        nextRetryAt = 0L
                    }
                    !result.retryable -> nextRetryAt = WAIT_FOR_CONFIG
                    else -> {
                        consecutiveFailures++
                        val backoff = (current.timings.minRetryBackoffMs shl (consecutiveFailures - 1).coerceAtMost(4))
                            .coerceAtMost(current.timings.maxRetryBackoffMs)
                        nextRetryAt = System.currentTimeMillis() + backoff
                        UploadWorker.enqueue(this)
                    }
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

    /**
     * Hẹn lần kiểm tra kế tiếp: lúc mẫu cũ nhất hết độ trễ tối đa, nhưng không sớm hơn
     * lúc hết thời gian chờ sau lỗi. Nhờ vậy khi máy chủ lỗi, service không bị đánh thức
     * mỗi giây; khi URL trống/sai thì không hẹn gì cho tới khi người dùng sửa URL.
     * Gọi trên uploadExecutor.
     */
    private fun scheduleLatencyCheck(current: TrackingPolicy) {
        val oldest = database.oldestCapturedAt()
        val retryAt = nextRetryAt
        val offline = waitingForNetwork
        mainHandler.post {
            mainHandler.removeCallbacks(latencyCheck)
            if (oldest != null && isRunning && retryAt != WAIT_FOR_CONFIG && !offline) {
                val dueAt = maxOf(oldest + current.maxLatencyMs, retryAt)
                val delay = (dueAt - System.currentTimeMillis()).coerceAtLeast(1_000L)
                mainHandler.postDelayed(latencyCheck, delay)
                // Handler không chạy khi máy ở Doze (màn hình tắt lâu): đặt thêm alarm được
                // phép đánh thức máy để phần còn lại vẫn được gửi gần đúng hạn.
                if (delay >= ALARM_MIN_DELAY_MS) scheduleFlushAlarm(delay) else cancelFlushAlarm()
            } else {
                cancelFlushAlarm()
            }
        }
    }

    private fun flushIntent(): PendingIntent = PendingIntent.getBroadcast(
        this, 2, Intent(this, FlushReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /**
     * setAndAllowWhileIdle: alarm không chính xác (không cần quyền exact alarm), vẫn được giao
     * khi máy ở Doze, nhưng hệ thống có thể dồn lại tới vài phút để tiết kiệm pin.
     */
    private fun scheduleFlushAlarm(delayMs: Long) {
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + delayMs,
            flushIntent()
        )
    }

    private fun cancelFlushAlarm() {
        alarmManager.cancel(flushIntent())
    }

    private fun publishPolicy(policy: TrackingPolicy) {
        prefs.edit()
            .putInt(PREF_INTERVAL, policy.intervalSeconds.toInt())
            .putInt(PREF_BATCH_SIZE, policy.batchSize)
            .putString(PREF_PROVIDER, sourceLabel(policy))
            .putBoolean(PREF_STATIONARY, policy.stationary)
            .putInt(PREF_MAX_LATENCY_S, (policy.maxLatencyMs / 1000).toInt())
            .apply()
    }

    private fun cancelTimers() {
        mainHandler.removeCallbacks(latencyCheck)
        mainHandler.removeCallbacks(noFixFallback)
        mainHandler.removeCallbacks(stationaryCheck)
    }

    private fun stopTracking() {
        isRunning = false
        engine?.stop()
        endSession()
        cancelTimers()
        isStationary = false
        sensorManager.cancelTriggerSensor(motionListener, significantMotion)
        prefs.edit()
            .putBoolean(PREF_IS_TRACKING, false)
            .putBoolean(PREF_STATIONARY, false)
            .apply()
        cancelFlushAlarm()
        // Phần còn lại trong hàng đợi được WorkManager gửi nốt khi có mạng.
        if (database.count() > 0) UploadWorker.enqueue(this)
        broadcastStatus("Đã dừng")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun durationText(seconds: Long): String =
        if (seconds < 60 || seconds % 60 != 0L) "$seconds giây" else "${seconds / 60} phút"

    private fun statusPrefix(policy: TrackingPolicy): String =
        if (policy.batteryBand == TrackingPolicy.BatteryBand.CRITICAL) "Pin yếu · " else ""

    private fun sourceLabel(policy: TrackingPolicy): String =
        if (engine?.id == LocationEngine.REPLAY) {
            "tuyến mô phỏng"
        } else if (engine?.id == LocationEngine.FUSED) {
            when (policy.priority) {
                TrackingPolicy.Priority.HIGH_ACCURACY -> "Fused (chính xác cao)"
                TrackingPolicy.Priority.BALANCED -> "Fused (cân bằng)"
                TrackingPolicy.Priority.LOW_POWER -> "Fused (tiết kiệm)"
            }
        } else {
            when (policy.provider) {
                LocationManager.GPS_PROVIDER -> "GPS"
                LocationManager.NETWORK_PROVIDER -> "mạng (Wi-Fi/cell)"
                null -> "không có"
                else -> policy.provider
            }
        }

    private fun registerLocalReceiver(receiver: BroadcastReceiver, filter: IntentFilter): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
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
        // Lưu dạng có cấu trúc để giao diện tự định dạng (toạ độ, sai số, "N giây trước").
        prefs.edit()
            .putString(PREF_LAST_LAT, location.latitude.toString())
            .putString(PREF_LAST_LON, location.longitude.toString())
            .putFloat(PREF_LAST_ACCURACY, location.accuracy)
            .putLong(PREF_LAST_FIX_AT, capturedAtOf(location))
            .apply()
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
