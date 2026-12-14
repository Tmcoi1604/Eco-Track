package vn.tupmdd.energytracking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Nhận alarm "đến hạn gửi" do TrackingService đặt bằng setAndAllowWhileIdle. Khi máy ở Doze,
 * Handler trong service không chạy, nhưng alarm loại này vẫn được giao (hệ thống giữ CPU thức
 * trong lúc receiver chạy). Receiver gửi hết hàng đợi; lỗi thì giao cho WorkManager.
 */
class FlushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                if (LocationDatabase.getInstance(app).count() > 0) {
                    val batch = app.getSharedPreferences(LocationUploader.PREFS, Context.MODE_PRIVATE)
                        .getInt(TrackingService.PREF_BATCH_SIZE, 1)
                    val result = LocationUploader.upload(app, batch, flushAll = true)
                    if (result.failed && result.retryable) UploadWorker.enqueue(app)
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}
