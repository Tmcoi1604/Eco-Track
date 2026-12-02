package vn.tupmdd.energytracking

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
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
    private var callback: LocationCallback? = null
    private var cachedLast: Location? = null

    override fun start(policy: TrackingPolicy, onLocation: (Location) -> Unit): String? {
        stop()
        val priority = when (policy.priority) {
            TrackingPolicy.Priority.HIGH_ACCURACY -> Priority.PRIORITY_HIGH_ACCURACY
            TrackingPolicy.Priority.BALANCED -> Priority.PRIORITY_BALANCED_POWER_ACCURACY
            TrackingPolicy.Priority.LOW_POWER -> Priority.PRIORITY_LOW_POWER
        }
        val intervalMs = policy.intervalSeconds * 1000
        val request = LocationRequest.Builder(priority, intervalMs)
            .setMinUpdateIntervalMillis(intervalMs)
            .setMinUpdateDistanceMeters(policy.minDistanceMeters)
            // Cho phép hệ thống gom nhiều vị trí rồi giao một lần: CPU và app thức ít lần hơn.
            .setMaxUpdateDelayMillis(maxOf(policy.maxUpdateDelayMs, intervalMs))
            .build()
        val next = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.locations.forEach(onLocation)
            }
        }
        callback = next
        client.requestLocationUpdates(request, next, Looper.getMainLooper())
        client.lastLocation.addOnSuccessListener { cachedLast = it }
        return "fused"
    }

    override fun stop() {
        callback?.let { client.removeLocationUpdates(it) }
        callback = null
    }

    override fun lastKnown(policy: TrackingPolicy): Location? = cachedLast
}
