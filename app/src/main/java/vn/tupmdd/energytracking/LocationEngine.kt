package vn.tupmdd.energytracking

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 * Cách lấy vị trí, để so sánh trong thí nghiệm:
 * - [PlatformEngine]: LocationManager của Android, app tự chọn GPS hoặc network provider.
 * - [FusedEngine]: Fused Location của Google Play Services, hệ thống tự phối hợp
 *   GPS/Wi-Fi/cell/cảm biến theo mức ưu tiên và có thể gom vị trí ở phần cứng.
 */
interface LocationEngine {
    /** "platform" hoặc "fused", được ghi vào phiên đo. */
    val id: String

    /**
     * Bắt đầu (hoặc thay thế) yêu cầu vị trí theo [policy].
     * Trả về nhãn nguồn đang dùng để tính thời gian bật, hoặc null nếu không bắt đầu được.
     */
    fun start(policy: TrackingPolicy, onLocation: (Location) -> Unit): String?

    fun stop()

    /** Vị trí gần nhất đã biết (không bật nguồn mới), có thể null. */
    fun lastKnown(policy: TrackingPolicy): Location?

    companion object {
        const val PLATFORM = "platform"
        const val FUSED = "fused"

        fun isFusedAvailable(context: Context): Boolean =
            GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

        /** Tạo engine theo cài đặt; nếu máy không có Google Play Services thì dùng Platform. */
        fun create(context: Context, requested: String): LocationEngine =
            if (requested == FUSED && isFusedAvailable(context)) {
                FusedEngine(context)
            } else {
                PlatformEngine(context)
            }
    }
}

@SuppressLint("MissingPermission") // TrackingService kiểm tra quyền trước khi gọi start().
class PlatformEngine(context: Context) : LocationEngine, LocationListener {
    override val id = LocationEngine.PLATFORM
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var callback: ((Location) -> Unit)? = null

    override fun start(policy: TrackingPolicy, onLocation: (Location) -> Unit): String? {
        stop()
        val provider = policy.provider ?: return null
        callback = onLocation
        // Chỉ một provider cho mỗi chế độ: không bật song song GPS và network.
        manager.requestLocationUpdates(
            provider,
            policy.intervalSeconds * 1000,
            policy.minDistanceMeters,
            this,
            Looper.getMainLooper()
        )
        return provider
    }

    override fun stop() {
        manager.removeUpdates(this)
        callback = null
    }

    override fun lastKnown(policy: TrackingPolicy): Location? =
        policy.provider?.let { manager.getLastKnownLocation(it) }

    override fun onLocationChanged(location: Location) {
        callback?.invoke(location)
    }

    // Bật/tắt provider được TrackingService theo dõi qua PROVIDERS_CHANGED.
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit
}

@SuppressLint("MissingPermission")
class FusedEngine(context: Context) : LocationEngine {
    override val id = LocationEngine.FUSED
    private val client = LocationServices.getFusedLocationProviderClient(context)
    private val handler = Handler(Looper.getMainLooper())
    private var callback: LocationCallback? = null
    private var cachedLast: Location? = null

    /**
     * Gom vị trí (setMaxUpdateDelayMillis) không chạy được trên mọi máy: có bản Google Play
     * Services nhận vị trí nhưng giữ mãi trong bộ gom, không giao cho app. Khi phát hiện
     * điều đó, engine tắt gom cho tới hết vòng đời (một phiên theo dõi).
     */
    private var batchingBroken = false
    private var lastDelivered: Location? = null
    private var lastDeliveryAt = 0L
    /** Mốc bắt đầu cửa sổ chờ hiện tại của watchdog (lần giao gần nhất hoặc lần mở lại). */
    private var windowStart = 0L
    private var flushTried = false
    private var watchdog: Runnable? = null

    override fun start(policy: TrackingPolicy, onLocation: (Location) -> Unit): String? {
        stop()
        val priority = when (policy.priority) {
            TrackingPolicy.Priority.HIGH_ACCURACY -> Priority.PRIORITY_HIGH_ACCURACY
            TrackingPolicy.Priority.BALANCED -> Priority.PRIORITY_BALANCED_POWER_ACCURACY
            TrackingPolicy.Priority.LOW_POWER -> Priority.PRIORITY_LOW_POWER
        }
        val intervalMs = policy.intervalSeconds * 1000
        val batchDelayMs = policy.maxUpdateDelayMs
        // Hệ thống chỉ gom khi độ trễ tối đa ít nhất gấp đôi chu kỳ.
        val batching = !batchingBroken && batchDelayMs >= intervalMs * 2
        val request = LocationRequest.Builder(priority, intervalMs)
            .setMinUpdateIntervalMillis(intervalMs)
            .setMinUpdateDistanceMeters(policy.minDistanceMeters)
            // Cho phép hệ thống gom nhiều vị trí rồi giao một lần: CPU và app thức ít lần hơn.
            .setMaxUpdateDelayMillis(if (batching) batchDelayMs else 0L)
            // Không chờ vị trí "đủ chính xác" mới giao lần đầu: tránh trễ vô ích ở mức tiết kiệm.
            .setWaitForAccurateLocation(false)
            .build()
        val next = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                if (result.locations.isEmpty()) return
                lastDelivered = result.lastLocation
                lastDeliveryAt = System.currentTimeMillis()
                windowStart = lastDeliveryAt
                flushTried = false
                result.locations.forEach(onLocation)
            }
        }
        callback = next
        lastDeliveryAt = System.currentTimeMillis()
        windowStart = lastDeliveryAt
        flushTried = false
        client.requestLocationUpdates(request, next, Looper.getMainLooper())
        client.lastLocation.addOnSuccessListener { cachedLast = it }
        if (batching) scheduleWatchdog(policy, onLocation, batchDelayMs + WATCHDOG_SLACK_MS)
        return "fused"
    }

    /**
     * Đến hạn gom (độ trễ tối đa + 15 giây) mà chưa có vị trí nào được giao: gọi
     * flushLocations() để ép Play Services giao những vị trí đang giữ. Máy gom đúng sẽ tự giao
     * trước hạn nên không bị ảnh hưởng. Đã ép mà vẫn không có gì, trong khi Fused thực sự có
     * vị trí mới hơn và đã di chuyển đủ xa, thì tắt gom cho tới hết phiên.
     */
    private fun scheduleWatchdog(
        policy: TrackingPolicy,
        onLocation: (Location) -> Unit,
        deadlineMs: Long,
        delayMs: Long = deadlineMs
    ) {
        watchdog?.let { handler.removeCallbacks(it) }
        val check = Runnable {
            if (callback == null) return@Runnable
            val silentFor = System.currentTimeMillis() - windowStart
            when {
                silentFor < deadlineMs ->
                    scheduleWatchdog(policy, onLocation, deadlineMs, deadlineMs - silentFor)
                !flushTried -> {
                    flushTried = true
                    Log.w(TAG, "Quá hạn gom mà chưa nhận vị trí, ép giao bằng flushLocations()")
                    client.flushLocations()
                    scheduleWatchdog(policy, onLocation, deadlineMs, FLUSH_WAIT_MS)
                }
                else -> client.lastLocation.addOnSuccessListener { latest ->
                    if (callback == null) return@addOnSuccessListener
                    val previous = lastDelivered
                    val hasUndelivered = latest != null && latest.time > lastDeliveryAt &&
                        (previous == null || previous.distanceTo(latest) >= policy.minDistanceMeters)
                    if (hasUndelivered) {
                        Log.w(TAG, "Gom vị trí bị kẹt trên máy này, chuyển sang giao từng vị trí")
                        batchingBroken = true
                        start(policy, onLocation)
                    } else {
                        // Không có vị trí mới (ví dụ đứng yên): mở cửa sổ chờ mới.
                        flushTried = false
                        windowStart = System.currentTimeMillis()
                        scheduleWatchdog(policy, onLocation, deadlineMs)
                    }
                }
            }
        }
        watchdog = check
        handler.postDelayed(check, delayMs)
    }

    override fun stop() {
        watchdog?.let { handler.removeCallbacks(it) }
        watchdog = null
        callback?.let { client.removeLocationUpdates(it) }
        callback = null
    }

    override fun lastKnown(policy: TrackingPolicy): Location? = cachedLast

    private companion object {
        const val TAG = "EcoTrackFused"
        const val WATCHDOG_SLACK_MS = 15_000L
        const val FLUSH_WAIT_MS = 15_000L
    }
}
