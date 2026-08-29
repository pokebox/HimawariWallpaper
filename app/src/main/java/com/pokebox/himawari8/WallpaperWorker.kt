package com.pokebox.himawari8

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/** 后台自动更新任务。doWork 已在后台线程执行。 */
class WallpaperWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {

    override fun doWork(): Result {
        Logger.init(applicationContext)
        Logger.sep("后台周期任务触发")
        val ok = try {
            WallpaperUpdater.run(applicationContext)
        } catch (e: Exception) {
            Logger.e("后台任务异常", e)
            false
        }
        Logger.i("后台任务结束 结果=${if (ok) "成功" else "将重试"}")
        return if (ok) Result.success() else Result.retry()
    }
}
