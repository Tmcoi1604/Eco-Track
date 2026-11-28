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
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class MainActivity : AppCompatActivity() {
    private var isTracking = false

    private val statsPreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == TrackingService.PREF_INTERVAL ||
                key == TrackingService.PREF_BATCHES ||
                key == TrackingService.PREF_QUEUE
            ) {
                renderStats(prefs)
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
            intent.getStringExtra(TrackingService.EXTRA_SERVER_STATUS)?.let {
                findViewById<TextView>(R.id.serverStatusText).text = it
            }
            val batches = intent.getIntExtra(TrackingService.EXTRA_BATCHES, -1)
            val queue = intent.getIntExtra(TrackingService.EXTRA_QUEUE, -1)
            val interval = intent.getIntExtra(TrackingService.EXTRA_INTERVAL, -1)
            if (batches >= 0 && queue >= 0 && interval >= 0) {
                showStats(interval.toLong(), batches, queue)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("eco_track", MODE_PRIVATE)
        val serverInput = findViewById<TextInputEditText>(R.id.serverUrl)
        serverInput.setText(
            prefs.getString("server_url", "http://10.0.2.2:8080/api/locations")
        )

        val modeGroup = findViewById<RadioGroup>(R.id.modeGroup)
        when (prefs.getString("mode", "eco")) {
            "balanced" -> findViewById<android.widget.RadioButton>(R.id.balancedMode).isChecked = true
            "precision" -> findViewById<android.widget.RadioButton>(R.id.precisionMode).isChecked = true
            else -> findViewById<android.widget.RadioButton>(R.id.ecoMode).isChecked = true
        }

        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.balancedMode -> "balanced"
                R.id.precisionMode -> "precision"
                else -> "eco"
            }
            prefs.edit().putString("mode", mode).apply()
        }

        findViewById<MaterialButton>(R.id.startStopButton).setOnClickListener {
            if (isTracking) stopTracking() else requestPermissionsAndStart()
        }

        updateBatteryInfo()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(TrackingService.ACTION_UPDATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(updateReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(updateReceiver, filter)
        }
        val prefs = getSharedPreferences("eco_track", MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(statsPreferenceListener)
        renderStats(prefs)
    }

    override fun onStop() {
        super.onStop()
        getSharedPreferences("eco_track", MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(statsPreferenceListener)
        try {
            unregisterReceiver(updateReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun requestPermissionsAndStart() {
        val serverInput = findViewById<TextInputEditText>(R.id.serverUrl)
        getSharedPreferences("eco_track", MODE_PRIVATE)
            .edit()
            .putString("server_url", serverInput.text?.toString()?.trim().orEmpty())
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
        isTracking = true
        findViewById<TextView>(R.id.statusText).text = "Đang khởi động dịch vụ..."
        findViewById<TextView>(R.id.locationText).text = "Đang chờ tín hiệu GPS/mạng..."
        val serverUrl = findViewById<TextInputEditText>(R.id.serverUrl).text?.toString().orEmpty()
        findViewById<TextView>(R.id.serverStatusText).text =
            if (serverUrl.contains("10.0.2.2")) {
                "10.0.2.2 chỉ dùng trên Emulator; điện thoại thật cần IP máy tính"
            } else {
                "Chờ vị trí đầu tiên để gửi dữ liệu"
            }
        findViewById<TextView>(R.id.statsText).text =
            "Chu kỳ: đang cập nhật\nĐã gửi: 0 batch\nHàng đợi: đang cập nhật"
        findViewById<MaterialButton>(R.id.startStopButton).text = "Dừng theo dõi"
        val intent = Intent(this, TrackingService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopTracking() {
        isTracking = false
        findViewById<TextView>(R.id.statusText).text = "Đang dừng"
        findViewById<TextView>(R.id.serverStatusText).text = "Đã dừng gửi dữ liệu"
        findViewById<MaterialButton>(R.id.startStopButton).text = "Bắt đầu theo dõi"
        val intent = Intent(this, TrackingService::class.java).apply {
            action = TrackingService.ACTION_STOP
        }
        startService(intent)
    }

    private fun updateBatteryInfo() {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0) level * 100 / scale else null
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        findViewById<TextView>(R.id.batteryText).text =
            if (percent != null) "Pin: $percent%${if (charging) " · Đang sạc" else ""}" else "Pin: --"
    }

    private fun renderStats(prefs: SharedPreferences) {
        val interval = prefs.getInt(TrackingService.PREF_INTERVAL, -1)
        val batches = prefs.getInt(TrackingService.PREF_BATCHES, -1)
        val queue = prefs.getInt(TrackingService.PREF_QUEUE, -1)
        if (interval >= 0 && batches >= 0 && queue >= 0) {
            showStats(interval.toLong(), batches, queue)
        }
    }

    private fun showStats(interval: Long, batches: Int, queue: Int) {
        findViewById<TextView>(R.id.statsText).text =
            "Chu kỳ: $interval giây\nĐã gửi: $batches batch\nHàng đợi: $queue mẫu"
    }
}
