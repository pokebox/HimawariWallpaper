package com.pokebox.himawari8

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机完成 / 应用更新后，重新排定定时更新任务。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Logger.init(context)
                Logger.i("收到开机/更新广播 action=${intent.action}")
                if (Prefs.autoUpdate(context)) {
                    // 必须无条件重排：AlarmManager 的闹钟在设备重启后会被系统清空，
                    // 但 Prefs 里的 nextAlarmAt 仍是重启前的旧值，若走 Scheduler.enable()
                    // 的「已排定则跳过」判断会被误判为仍在排队，导致开机后自动更新静默失效。
                    AlarmScheduler.scheduleNext(context)
                    // 同时拉起常驻服务（内部已处理后台启动限制，失败会自行忽略）
                    WallpaperForegroundService.start(context)
                }
            }
        }
    }
}
