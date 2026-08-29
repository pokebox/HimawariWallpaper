package com.pokebox.himawari8

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机完成 / 应用更新后，重新排定周期更新任务。
 *（WorkManager 的任务在重启后仍保留，但显式重排可确保间隔等设置生效。）
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Logger.init(context)
                Logger.i("收到开机/更新广播 action=${intent.action}")
                if (Prefs.autoUpdate(context)) Scheduler.enable(context)
            }
        }
    }
}
