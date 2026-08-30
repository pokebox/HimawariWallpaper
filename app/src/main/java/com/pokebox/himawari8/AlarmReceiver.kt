package com.pokebox.himawari8

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 定时闹钟到点：执行一次壁纸更新。
 *
 * 顺序要点：**先排定下一次，再执行本次更新**。
 * 这样即使本次执行耗时过长被系统杀掉、或网络失败，下一次闹钟早已落定，
 * 自动更新链条不会断。若反过来（先做后排），一次失败就会让定时永久停摆。
 *
 * 执行体用 goAsync() 保持进程在后台线程工作期间不被回收。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmScheduler.ACTION_TICK) return
        Logger.init(context)
        Logger.sep("定时闹钟到点")

        // 1) 先把下一次排好，保证链条不断
        if (Prefs.autoUpdate(context)) {
            AlarmScheduler.scheduleNext(context)
        } else {
            Logger.i("自动更新已关闭，不再排定下一次")
            Prefs.setNextAlarmAt(context, 0L)
        }

        // 2) 再执行本次更新（goAsync 让后台线程执行期间进程不被回收）
        val result = goAsync()
        Thread {
            try {
                WallpaperUpdater.run(context.applicationContext)
            } catch (e: Exception) {
                Logger.e("定时任务执行异常", e)
            } finally {
                result.finish()
            }
        }.start()
    }
}
