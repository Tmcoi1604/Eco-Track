package vn.tupmdd.energytracking

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.view.View
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private var isTracking = false
    private lateinit var bottomBar: LiquidBottomBar
    private lateinit var screens: List<ScrollView>
    private lateinit var results: ResultsScreen
    private val handler = Handler(Looper.getMainLooper())

    private val prefs: SharedPreferences
        get() = getSharedPreferences(LocationUploader.PREFS, MODE_PRIVATE)

    // Service ghi mọi trạng thái vào SharedPreferences nên chỉ cần nghe một nguồn.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        scheduleRender()
    }
    private val renderRunnable = Runnable { renderTracking() }

    /** Cập nhật "N giây trước" và màn Kết quả định kỳ khi đang mở. */
    private val ticker = object : Runnable {
        override fun run() {
            renderTracking()
            if (bottomBar.currentTab == TAB_RESULTS) results.render()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val locationGranted =
                result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                    result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (locationGranted) {
                startTracking()
            } else {
                findViewById<TextView>(R.id.accuracyText).text = "Cần cấp quyền vị trí để theo dõi"
            }
        }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = renderBattery(intent)
    }

    private val backToTrack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = bottomBar.select(TAB_TRACK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false

        bottomBar = findViewById(R.id.bottomBar)
        screens = listOf(
            findViewById(R.id.trackScreen),
            findViewById(R.id.resultsScreen),
            findViewById(R.id.settingsScreen)
        )
        results = ResultsScreen(this, findViewById(R.id.resultsScreen))
        applyWindowInsets()

        bottomBar.onTabSelected = { showTab(it, animate = true) }
        val tab = savedInstanceState?.getInt(STATE_TAB) ?: TAB_TRACK
        bottomBar.setTab(tab)
        showTab(tab, animate = false)
        onBackPressedDispatcher.addCallback(this, backToTrack)

        setupTrackScreen()
        setupSettingsScreen()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, bottomBar.currentTab)
    }

    override fun onStart() {
        super.onStart()
        val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(batteryReceiver, batteryFilter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(batteryReceiver, batteryFilter)
        }
        sticky?.let { renderBattery(it) }
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        renderTracking()
        renderServerStatus()
        handler.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(renderRunnable)
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    // ------------------------------------------------------------------ điều hướng

    private fun applyWindowInsets() {
        val root = findViewById<View>(R.id.root)
        val container = findViewById<View>(R.id.screenContainer)
        val extra = (16 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            container.setPadding(bars.left, bars.top, bars.right, 0)
            bottomBar.bottomInset = bars.bottom
            // Nội dung cuộn được tới phía trên thanh điều hướng.
            screens.forEach { it.setPadding(0, 0, 0, bottomBar.contentInset() + extra) }
            insets
        }
    }

    private fun showTab(index: Int, animate: Boolean) {
        screens.forEachIndexed { i, screen ->
            if (i == index) {
                screen.visibility = View.VISIBLE
                if (animate) {
                    screen.alpha = 0f
                    screen.animate().alpha(1f).setDuration(220).start()
                }
            } else {
                screen.visibility = View.GONE
            }
        }
        backToTrack.isEnabled = index != TAB_TRACK
        if (index == TAB_RESULTS) results.render()
    }

    // ------------------------------------------------------------------ màn Theo dõi

    private fun setupTrackScreen() {
        when (prefs.getString(TrackingService.PREF_MODE, TrackingPolicy.MODE_ECO)) {
            TrackingPolicy.MODE_BALANCED -> findViewById<RadioButton>(R.id.balancedMode).isChecked = true
            TrackingPolicy.MODE_PRECISION -> findViewById<RadioButton>(R.id.precisionMode).isChecked = true
            else -> findViewById<RadioButton>(R.id.ecoMode).isChecked = true
        }
        // Đổi chế độ khi đang theo dõi: service tự áp dụng cấu hình mới qua SharedPreferences.
        findViewById<RadioGroup>(R.id.modeGroup).setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.balancedMode -> TrackingPolicy.MODE_BALANCED
                R.id.precisionMode -> TrackingPolicy.MODE_PRECISION
                else -> TrackingPolicy.MODE_ECO
            }
            prefs.edit().putString(TrackingService.PREF_MODE, mode).apply()
        }
        findViewById<MaterialButton>(R.id.startStopButton).setOnClickListener {
            if (isTracking) stopTracking() else requestPermissionsAndStart()
        }
    }

    private fun scheduleRender() {
        handler.removeCallbacks(renderRunnable)
        handler.post(renderRunnable)
    }

    private fun renderTracking() {
        val prefs = prefs
        isTracking = prefs.getBoolean(TrackingService.PREF_IS_TRACKING, false)
        val mode = prefs.getString(TrackingService.PREF_MODE, TrackingPolicy.MODE_ECO) ?: TrackingPolicy.MODE_ECO
        val status = prefs.getString(TrackingService.PREF_STATUS, null).orEmpty()
        val stationary = isTracking && prefs.getBoolean(TrackingService.PREF_STATIONARY, false)
        val problem = isTracking && (status.startsWith("Thiếu") || status.startsWith("Hãy bật") || status.startsWith("Không có"))
        val waiting = isTracking && status.contains("chờ tín hiệu")

        // Chip trạng thái
        val chip = findViewById<TextView>(R.id.statusChip)
        val (chipText, chipBg, chipColor) = when {
            !isTracking -> Triple("Đã dừng", R.drawable.bg_chip_stopped, R.color.eco_text_secondary)
            problem -> Triple("Cần chú ý", R.drawable.bg_chip_waiting, R.color.eco_amber)
            stationary -> Triple("Đứng yên", R.drawable.bg_chip_waiting, R.color.eco_amber)
            waiting -> Triple("Đang chờ tín hiệu", R.drawable.bg_chip_waiting, R.color.eco_amber)
            else -> Triple("Đang theo dõi", R.drawable.bg_chip_live, R.color.eco_accent_dark)
        }
        chip.text = chipText
        chip.setBackgroundResource(chipBg)
        chip.setTextColor(getColor(chipColor))
        val live = isTracking && !problem && !stationary && !waiting
        chip.setCompoundDrawablesRelativeWithIntrinsicBounds(if (live) R.drawable.dot_live else 0, 0, 0, 0)
        chip.setPaddingRelative(dp(if (live) 8 else 12), 0, dp(12), 0)

        // Nguồn + chu kỳ
        val interval = prefs.getInt(TrackingService.PREF_INTERVAL, -1)
        val provider = prefs.getString(TrackingService.PREF_PROVIDER, null)
        findViewById<TextView>(R.id.sourceText).text = when {
            !isTracking -> ""
            provider != null && interval > 0 -> "$provider · mỗi ${duration(interval)}"
            else -> ""
        }

        // Vị trí
        val lat = prefs.getString(TrackingService.PREF_LAST_LAT, null)?.toDoubleOrNull()
        val lon = prefs.getString(TrackingService.PREF_LAST_LON, null)?.toDoubleOrNull()
        val fixAt = prefs.getLong(TrackingService.PREF_LAST_FIX_AT, 0L)
        val coordText = findViewById<TextView>(R.id.coordText)
        val accuracyText = findViewById<TextView>(R.id.accuracyText)
        if (lat != null && lon != null) {
            coordText.text = String.format(Locale.US, "%.5f, %.5f", lat, lon)
            val accuracy = prefs.getFloat(TrackingService.PREF_LAST_ACCURACY, 0f)
            accuracyText.text = "Sai số ±${accuracy.roundToInt()} m · ${relativeTime(fixAt)}"
        } else {
            coordText.text = "--"
            accuracyText.text = if (isTracking) {
                prefs.getString(TrackingService.PREF_LOCATION_TEXT, null) ?: "Đang chờ tín hiệu vị trí..."
            } else {
                "Chưa có vị trí"
            }
        }
        if (problem) accuracyText.text = status

        // Gom batch
        val batchSize = prefs.getInt(TrackingService.PREF_BATCH_SIZE, 0)
        val queue = prefs.getInt(TrackingService.PREF_QUEUE, 0)
        val maxLatency = prefs.getInt(TrackingService.PREF_MAX_LATENCY_S, 0)
        val progress = findViewById<LinearProgressIndicator>(R.id.batchProgress)
        val batchCount = findViewById<TextView>(R.id.batchCountText)
        val batchHint = findViewById<TextView>(R.id.batchHintText)
        if (isTracking && batchSize > 0) {
            batchCount.text = withUnit("${minOf(queue, batchSize)}", "/$batchSize mẫu", 14)
            progress.setProgressCompat(minOf(queue, batchSize) * 100 / batchSize, true)
            batchHint.text = if (batchSize <= 1) {
                "Gửi ngay khi có vị trí mới"
            } else {
                "Gửi khi đủ $batchSize mẫu hoặc sau tối đa ${duration(maxLatency)}"
            }
        } else {
            batchCount.text = "--"
            progress.setProgressCompat(0, false)
            batchHint.text = if (queue > 0) {
                "Còn $queue mẫu chờ gửi, sẽ tự gửi khi có mạng"
            } else {
                "Bắt đầu theo dõi để gom và gửi dữ liệu"
            }
        }

        // Ô số liệu
        val batches = prefs.getInt(TrackingService.PREF_BATCHES, 0)
        findViewById<TextView>(R.id.sentText).text = withUnit("$batches", " batch", 12)
        findViewById<TextView>(R.id.queueText).text = withUnit("$queue", " mẫu", 12)
        val serverStatus = prefs.getString(TrackingService.PREF_SERVER_STATUS, null).orEmpty()
        val serverState = findViewById<TextView>(R.id.serverStateText)
        when {
            serverStatus.contains("thất bại") || serverStatus.contains("lỗi") -> {
                serverState.text = "Lỗi"
                serverState.setTextColor(getColor(R.color.eco_danger))
            }
            serverStatus.startsWith("Đã gửi") -> {
                serverState.text = "OK"
                serverState.setTextColor(getColor(R.color.eco_accent_dark))
            }
            else -> {
                serverState.text = "--"
                serverState.setTextColor(getColor(R.color.eco_text))
            }
        }

        // Cấu hình + mô tả chế độ
        val fused = prefs.getString(TrackingService.PREF_ENGINE, LocationEngine.PLATFORM) == LocationEngine.FUSED
        val adaptive = prefs.getBoolean(TrackingService.PREF_ADAPTIVE, true)
        val demo = prefs.getBoolean(TrackingService.PREF_DEMO, false)
        val replay = demo && prefs.getBoolean(TrackingService.PREF_DEMO_REPLAY, false)
        findViewById<TextView>(R.id.configText).text =
            (if (demo) "DEMO · " else "") + (if (replay) "Mô phỏng" else if (fused) "Fused" else "Platform") + " · " + when {
                mode == TrackingPolicy.MODE_PRECISION -> "không thích ứng"
                adaptive -> "Thích ứng bật"
                else -> "Thích ứng tắt"
            }
        findViewById<TextView>(R.id.modeDescText).text = modeDescription(mode, fused, demo)

        // Nút chính
        val button = findViewById<MaterialButton>(R.id.startStopButton)
        if (isTracking) {
            button.text = getString(R.string.stop_tracking)
            button.setIconResource(R.drawable.ic_stop)
            button.backgroundTintList = getColorStateList(R.color.eco_text)
        } else {
            button.text = getString(R.string.start_tracking)
            button.setIconResource(R.drawable.ic_play)
            button.backgroundTintList = getColorStateList(R.color.eco_accent)
        }
        button.iconTint = getColorStateList(android.R.color.white)
        button.setTextColor(getColor(android.R.color.white))

        renderServerStatus()
    }

    /** Mô tả chế độ lấy thẳng từ TrackingPolicy, để giao diện luôn khớp tham số thật. */
    private fun modeDescription(mode: String, fused: Boolean, demo: Boolean): String {
        val policy = TrackingPolicy.resolve(
            mode, 100,
            setOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER),
            demo
        )
        val source = if (fused) {
            when (policy.priority) {
                TrackingPolicy.Priority.HIGH_ACCURACY -> "Fused chính xác cao"
                TrackingPolicy.Priority.BALANCED -> "Fused cân bằng"
                TrackingPolicy.Priority.LOW_POWER -> "Fused tiết kiệm"
            }
        } else if (policy.provider == android.location.LocationManager.GPS_PROVIDER) "GPS" else "Wi-Fi/cell"
        val head = "$source mỗi ${duration(policy.intervalSeconds.toInt())}, cách ${policy.minDistanceMeters.roundToInt()} m"
        return if (policy.batchSize <= 1) {
            "$head · gửi ngay từng mẫu (mốc so sánh)"
        } else {
            "$head · batch ${policy.batchSize} mẫu · trễ tối đa ${duration((policy.maxLatencyMs / 1000).toInt())}"
        }
    }

    private fun renderBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val battery = findViewById<TextView>(R.id.batteryText)
        battery.text = if (percent != null) "$percent%${if (charging) " · sạc" else ""}" else "--"
        battery.contentDescription = "Pin ${battery.text}"
    }

    /**
     * Lần đầu bắt đầu theo dõi: giải thích dữ liệu nào được thu thập và gửi đi đâu, chỉ
     * tiếp tục khi người dùng đồng ý (vị trí là dữ liệu cá nhân nhạy cảm).
     */
    private fun requestPermissionsAndStart() {
        if (prefs.getBoolean(PREF_PRIVACY_ACCEPTED, false)) {
            requestPermissionsThenStart()
            return
        }
        val server = prefs.getString(LocationUploader.PREF_SERVER_URL, "").orEmpty().ifBlank { "(chưa nhập)" }
        val insecure = server.startsWith("http://")
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Chia sẻ vị trí")
            .setMessage(
                "Khi đang theo dõi, Eco Track ghi vị trí của bạn (vĩ độ, kinh độ, sai số, độ cao, " +
                    "tốc độ, thời điểm) kèm một mã thiết bị ngẫu nhiên, rồi gửi tới máy chủ:\n\n$server\n\n" +
                    (if (insecure) "Kết nối này là HTTP không mã hoá: chỉ dùng trong mạng thử nghiệm.\n\n" else "") +
                    "Ứng dụng không thu thập khi đã dừng theo dõi. Kết quả đo trên máy xoá được trong " +
                    "Cài đặt → Xoá kết quả đo; dữ liệu đã gửi do máy chủ quản lý."
            )
            .setNegativeButton("Không đồng ý", null)
            .setPositiveButton("Đồng ý") { _, _ ->
                prefs.edit().putBoolean(PREF_PRIVACY_ACCEPTED, true).apply()
                requestPermissionsThenStart()
            }
            .show()
    }

    private fun requestPermissionsThenStart() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isEmpty()) startTracking() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun startTracking() {
        prefs.edit()
            .putString(TrackingService.PREF_STATUS, "Đang chờ tín hiệu vị trí")
            .putString(TrackingService.PREF_SERVER_STATUS, "Chờ vị trí đầu tiên để gửi dữ liệu")
            .apply()
        ContextCompat.startForegroundService(this, Intent(this, TrackingService::class.java))
    }

    private fun stopTracking() {
        startService(Intent(this, TrackingService::class.java).apply { action = TrackingService.ACTION_STOP })
    }

    // ------------------------------------------------------------------ màn Cài đặt

    private fun setupSettingsScreen() {
        val serverInput = findViewById<TextInputEditText>(R.id.serverUrl)
        serverInput.setText(
            prefs.getString(LocationUploader.PREF_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
        )
        if (!prefs.contains(LocationUploader.PREF_SERVER_URL)) {
            prefs.edit().putString(LocationUploader.PREF_SERVER_URL, DEFAULT_SERVER_URL).apply()
        }
        serverInput.doAfterTextChanged {
            prefs.edit().putString(LocationUploader.PREF_SERVER_URL, it?.toString()?.trim().orEmpty()).apply()
        }

        // Hai biến thí nghiệm; service tự áp dụng qua SharedPreferences (mở phiên đo mới).
        val fusedSwitch = findViewById<MaterialSwitch>(R.id.fusedSwitch)
        val fusedAvailable = LocationEngine.isFusedAvailable(this)
        fusedSwitch.isChecked = fusedAvailable &&
            prefs.getString(TrackingService.PREF_ENGINE, LocationEngine.PLATFORM) == LocationEngine.FUSED
        fusedSwitch.isEnabled = fusedAvailable
        if (!fusedAvailable) {
            findViewById<TextView>(R.id.fusedHint).text = "Máy không có Google Play Services"
        }
        fusedSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit()
                .putString(TrackingService.PREF_ENGINE, if (checked) LocationEngine.FUSED else LocationEngine.PLATFORM)
                .apply()
        }
        val adaptiveSwitch = findViewById<MaterialSwitch>(R.id.adaptiveSwitch)
        adaptiveSwitch.isChecked = prefs.getBoolean(TrackingService.PREF_ADAPTIVE, true)
        adaptiveSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(TrackingService.PREF_ADAPTIVE, checked).apply()
        }

        val demoSwitch = findViewById<MaterialSwitch>(R.id.demoSwitch)
        demoSwitch.isChecked = prefs.getBoolean(TrackingService.PREF_DEMO, false)
        findViewById<View>(R.id.demoRow).setOnClickListener { demoSwitch.toggle() }

        val replaySwitch = findViewById<MaterialSwitch>(R.id.replaySwitch)
        replaySwitch.isChecked = prefs.getBoolean(TrackingService.PREF_DEMO_REPLAY, false)
        replaySwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(TrackingService.PREF_DEMO_REPLAY, checked).apply()
        }
        findViewById<View>(R.id.replayRow).setOnClickListener { replaySwitch.toggle() }
        // Tuyến mô phỏng chỉ dùng được khi bật chế độ demo.
        fun syncReplay(demoOn: Boolean) {
            findViewById<View>(R.id.replayRow).visibility = if (demoOn) View.VISIBLE else View.GONE
            findViewById<View>(R.id.replayDivider).visibility = if (demoOn) View.VISIBLE else View.GONE
        }
        syncReplay(demoSwitch.isChecked)
        demoSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(TrackingService.PREF_DEMO, checked).apply()
            syncReplay(checked)
        }

        // Chạm vào cả hàng (không chỉ công tắc) để bật/tắt: vùng chạm lớn hơn.
        findViewById<View>(R.id.fusedRow).setOnClickListener { if (fusedSwitch.isEnabled) fusedSwitch.toggle() }
        findViewById<View>(R.id.adaptiveRow).setOnClickListener { adaptiveSwitch.toggle() }

        findViewById<View>(R.id.exportRow).setOnClickListener { results.exportCsv() }
        findViewById<View>(R.id.clearRow).setOnClickListener { results.confirmClear() }
    }

    private fun renderServerStatus() {
        val status = prefs.getString(TrackingService.PREF_SERVER_STATUS, null) ?: return
        val view = findViewById<TextView>(R.id.serverStatusText)
        view.text = status
        val dotColor = when {
            status.contains("thất bại") || status.contains("lỗi") -> R.color.eco_danger
            status.startsWith("Đã gửi") -> R.color.eco_accent
            else -> R.color.eco_neutral_bar
        }
        view.compoundDrawablesRelative[0]?.mutate()?.setTint(getColor(dotColor))
    }

    // ------------------------------------------------------------------ tiện ích

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    /** Số đậm kèm đơn vị nhỏ, màu phụ (ví dụ "6" + "/10 mẫu"). */
    private fun withUnit(value: String, unit: String, unitSp: Int): CharSequence =
        SpannableStringBuilder(value).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val start = length
            append(unit)
            setSpan(AbsoluteSizeSpan(unitSp, true), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(getColor(R.color.eco_muted)), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    private fun duration(seconds: Int): String = when {
        seconds <= 0 -> "--"
        seconds < 60 -> "$seconds giây"
        seconds % 60 == 0 -> "${seconds / 60} phút"
        else -> String.format(Locale("vi", "VN"), "%.1f phút", seconds / 60.0)
    }

    private fun relativeTime(at: Long): String {
        if (at <= 0) return "--"
        val seconds = ((System.currentTimeMillis() - at) / 1000).coerceAtLeast(0)
        return when {
            seconds < 5 -> "vừa xong"
            seconds < 60 -> "$seconds giây trước"
            seconds < 3600 -> "${seconds / 60} phút trước"
            else -> SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()).format(Date(at))
        }
    }

    companion object {
        private const val TAB_TRACK = 0
        private const val TAB_RESULTS = 1
        private const val STATE_TAB = "tab"
        private const val TICK_MS = 5_000L
        private const val PREF_PRIVACY_ACCEPTED = "privacy_accepted"
        private const val DEFAULT_SERVER_URL = "http://10.0.2.2:8080/api/locations"
    }
}
