package com.pokebox.himawari8

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/** 后台自动更新任务。doWork 已在后台线程执行。 */
class WallpaperWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {

    override fun doWork(): Result {
        val ok = try {
            WallpaperUpdater.run(applicationContext)
        } catch (e: Exception) {
            false
        }
        return if (ok) Result.success() else Result.retry()
    }
}
