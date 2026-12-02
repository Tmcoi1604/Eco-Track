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
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText

class MainActivity : AppCompatActivity() {
    private var isTracking = false

    private val prefs: SharedPreferences
        get() = getSharedPreferences(LocationUploader.PREFS, MODE_PRIVATE)

    private val statsPreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            when (key) {
                TrackingService.PREF_INTERVAL,
                TrackingService.PREF_PROVIDER,
                TrackingService.PREF_BATCH_SIZE,
                TrackingService.PREF_STATIONARY,
                TrackingService.PREF_BATCHES,
                TrackingService.PREF_QUEUE -> renderStats(prefs)
                TrackingService.PREF_SERVER_STATUS -> renderServerStatus(prefs)
                TrackingService.PREF_IS_TRACKING -> renderTrackingState(prefs)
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
                findViewById<TextView>(R.id.statusText).text = "Cần cấp quyền vị trí"
            }
        }

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            intent.getStringExtra(TrackingService.EXTRA_STATUS)?.let {
                findViewById<TextView>(R.id.statusText).text = it
            }
            intent.getStringExtra(TrackingService.EXTRA_LOCATION)?.let {
                findViewById<TextView>(R.id.locationText).text = it
            }
            intent.getStringExtra(TrackingService.EXTRA_BATTERY)?.let {
                findViewById<TextView>(R.id.batteryText).text = it
            }
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = renderBattery(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val serverInput = findViewById<TextInputEditText>(R.id.serverUrl)
        serverInput.setText(
            prefs.getString(LocationUploader.PREF_SERVER_URL, "http://10.0.2.2:8080/api/locations")
        )

        when (prefs.getString(TrackingService.PREF_MODE, TrackingPolicy.MODE_ECO)) {
            TrackingPolicy.MODE_BALANCED -> findViewById<RadioButton>(R.id.balancedMode).isChecked = true
            TrackingPolicy.MODE_PRECISION -> findViewById<RadioButton>(R.id.precisionMode).isChecked = true
            else -> findViewById<RadioButton>(R.id.ecoMode).isChecked = true
        }

        // Đổi chế độ khi đang theo dõi: service tự áp dụng policy mới qua SharedPreferences.
        findViewById<RadioGroup>(R.id.modeGroup).setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.balancedMode -> TrackingPolicy.MODE_BALANCED
                R.id.precisionMode -> TrackingPolicy.MODE_PRECISION
                else -> TrackingPolicy.MODE_ECO
            }
            prefs.edit().putString(TrackingService.PREF_MODE, mode).apply()
        }

        // Hai biến thí nghiệm của Giai đoạn 3; service tự áp dụng qua SharedPreferences.
        val fusedSwitch = findViewById<MaterialSwitch>(R.id.fusedSwitch)
        val fusedAvailable = LocationEngine.isFusedAvailable(this)
        fusedSwitch.isChecked =
            fusedAvailable && prefs.getString(TrackingService.PREF_ENGINE, LocationEngine.PLATFORM) == LocationEngine.FUSED
        fusedSwitch.isEnabled = fusedAvailable
        if (!fusedAvailable) fusedSwitch.text = "Fused Location: máy không có Google Play Services"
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

        findViewById<MaterialButton>(R.id.startStopButton).setOnClickListener {
            if (isTracking) stopTracking() else requestPermissionsAndStart()
        }
        findViewById<MaterialButton>(R.id.resultsButton).setOnClickListener {
            startActivity(Intent(this, ResultsActivity::class.java))
        }
    }

    override fun onStart() {
        super.onStart()
        val updateFilter = IntentFilter(TrackingService.ACTION_UPDATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(updateReceiver, updateFilter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(updateReceiver, updateFilter)
        }
        // Receiver sticky: nhận ngay trạng thái pin hiện tại và cập nhật khi pin đổi.
        val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(batteryReceiver, batteryFilter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(batteryReceiver, batteryFilter)
        }
        sticky?.let { renderBattery(it) }

        val prefs = prefs
        prefs.registerOnSharedPreferenceChangeListener(statsPreferenceListener)
        renderTrackingState(prefs)
        renderStats(prefs)
        renderServerStatus(prefs)
    }

    override fun onStop() {
        super.onStop()
        prefs.unregisterOnSharedPreferenceChangeListener(statsPreferenceListener)
        for (receiver in listOf(updateReceiver, batteryReceiver)) {
            try {
                unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private fun requestPermissionsAndStart() {
        val serverInput = findViewById<TextInputEditText>(R.id.serverUrl)
        prefs.edit()
            .putString(LocationUploader.PREF_SERVER_URL, serverInput.text?.toString()?.trim().orEmpty())
            .apply()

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
        setTrackingUi(true)
        findViewById<TextView>(R.id.statusText).text = "Đang khởi động dịch vụ..."
        findViewById<TextView>(R.id.locationText).text = "Đang chờ tín hiệu vị trí..."
        val serverUrl = findViewById<TextInputEditText>(R.id.serverUrl).text?.toString().orEmpty()
        prefs.edit()
            .putString(
                TrackingService.PREF_SERVER_STATUS,
                if (serverUrl.contains("10.0.2.2")) {
                    "10.0.2.2 chỉ dùng trên Emulator; điện thoại thật cần IP máy tính"
                } else {
                    "Chờ vị trí đầu tiên để gửi dữ liệu"
                }
            )
            .apply()
        ContextCompat.startForegroundService(this, Intent(this, TrackingService::class.java))
    }

    private fun stopTracking() {
        setTrackingUi(false)
        findViewById<TextView>(R.id.statusText).text = "Đang dừng"
        val intent = Intent(this, TrackingService::class.java).apply {
            action = TrackingService.ACTION_STOP
        }
        startService(intent)
    }

    private fun setTrackingUi(tracking: Boolean) {
        isTracking = tracking
        findViewById<MaterialButton>(R.id.startStopButton).text =
            getString(if (tracking) R.string.stop_tracking else R.string.start_tracking)
    }

    private fun renderTrackingState(prefs: SharedPreferences) {
        val tracking = prefs.getBoolean(TrackingService.PREF_IS_TRACKING, false)
        setTrackingUi(tracking)
        // Mở lại app khi service đang chạy: hiện trạng thái và vị trí cuối cùng.
        if (tracking) {
            prefs.getString(TrackingService.PREF_STATUS, null)?.let {
                findViewById<TextView>(R.id.statusText).text = it
            }
            prefs.getString(TrackingService.PREF_LOCATION_TEXT, null)?.let {
                findViewById<TextView>(R.id.locationText).text = it
            }
        }
    }

    private fun renderBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        findViewById<TextView>(R.id.batteryText).text =
            if (percent != null) "Pin: $percent%${if (charging) " · Đang sạc" else ""}" else "Pin: --"
    }

    private fun renderServerStatus(prefs: SharedPreferences) {
        prefs.getString(TrackingService.PREF_SERVER_STATUS, null)?.let {
            findViewById<TextView>(R.id.serverStatusText).text = it
        }
    }

    private fun renderStats(prefs: SharedPreferences) {
        val interval = prefs.getInt(TrackingService.PREF_INTERVAL, -1)
        if (interval < 0) return
        val provider = prefs.getString(TrackingService.PREF_PROVIDER, "--")
        val batchSize = prefs.getInt(TrackingService.PREF_BATCH_SIZE, 0)
        val batches = prefs.getInt(TrackingService.PREF_BATCHES, 0)
        val queue = prefs.getInt(TrackingService.PREF_QUEUE, 0)
        val stationary = if (prefs.getBoolean(TrackingService.PREF_STATIONARY, false)) " · đứng yên" else ""
        findViewById<TextView>(R.id.statsText).text =
            "Nguồn: $provider · Chu kỳ: $interval giây$stationary\n" +
                "Batch: $batchSize mẫu · Đã gửi: $batches batch\n" +
                "Hàng đợi: $queue mẫu"
    }
}
