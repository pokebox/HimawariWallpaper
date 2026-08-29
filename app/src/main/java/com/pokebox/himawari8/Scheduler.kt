package com.pokebox.himawari8

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/** 周期更新任务的排定与取消。 */
object Scheduler {

    private const val WORK_NAME = "himawari_periodic"

    /** 按当前设置排定（或更新）周期任务。 */
    fun enable(context: Context) {
        // WorkManager 周期任务最短 15 分钟，低于该值会被系统抬升
        val minutes = Prefs.intervalMin(context)
            .coerceAtLeast(Prefs.MIN_INTERVAL_MIN)
            .toLong()
        Logger.i("排定周期任务，间隔 = $minutes 分钟")

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<WallpaperWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun disable(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }
}
