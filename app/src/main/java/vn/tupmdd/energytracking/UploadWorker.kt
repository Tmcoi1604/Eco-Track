package vn.tupmdd.energytracking

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Gửi lại toàn bộ hàng đợi khi có mạng. Được lên lịch khi gửi thất bại hoặc khi
 * người dùng dừng theo dõi, nên dữ liệu không bị kẹt nếu điện thoại đứng yên.
 */
class UploadWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        if (LocationDatabase.getInstance(applicationContext).count() == 0) return Result.success()
        val result = LocationUploader.upload(applicationContext, BATCH_SIZE, flushAll = true)
        return when {
            !result.failed -> Result.success()
            // URL trống/sai: thử lại không có ích; service lên lịch lại khi người dùng sửa URL.
            !result.retryable -> Result.failure()
            else -> Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "eco_track_upload"
        private const val BATCH_SIZE = 50

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
