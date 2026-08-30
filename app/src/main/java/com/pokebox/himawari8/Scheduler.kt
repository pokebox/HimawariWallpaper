package com.pokebox.himawari8

import android.content.Context

/**
 * 自动更新的排定与取消（底层由 [AlarmScheduler] 的精确闹钟驱动）。
 *
 * 修复要点：旧实现每次进入界面都无条件用 WorkManager 的
 * ExistingPeriodicWorkPolicy.UPDATE 重排周期任务，会把周期计时清零重置；
 * 用户每开一次 App，下一次更新就被推后一个完整周期，表现就是「自动更新不工作」。
 * 现在改为：只在尚未排定 / 间隔变更 / 闹钟逾期这三种情况才重排。
 */
object Scheduler {

    /**
     * 确保定时更新已排定。
     *
     * @return true 表示需要立刻补一次更新（首次排定，或闹钟逾期未触发）。
     */
    fun enable(context: Context): Boolean {
        Logger.init(context)
        val minutes = Prefs.intervalMin(context).coerceAtLeast(Prefs.MIN_INTERVAL_MIN)
        val next = Prefs.nextAlarmAt(context)
        val now = System.currentTimeMillis()

        return when {
            next <= 0L -> {
                // 从未排定：首次安装 / 刚开机 / 刚重装
                Logger.i("尚未排定定时更新，按 ${minutes} 分钟排定")
                AlarmScheduler.scheduleNext(context)
                true // 顺便补一次更新，避免白等一个完整周期
            }

            next > now -> {
                // 仍在排队：保持不动，绝不清零重置
                Logger.i("定时更新已排定（剩 ${(next - now) / 60_000} 分钟），保持不变")
                false
            }

            else -> {
                // 闹钟已过期却没跑：部分 ROM 会杀后台闹钟，自愈重排并补一次更新
                Logger.w("闹钟逾期 ${(now - next) / 60_000} 分钟未触发，重新排定并补更")
                AlarmScheduler.scheduleNext(context)
                true
            }
        }
    }

    fun disable(context: Context) {
        AlarmScheduler.cancel(context)
    }

    /** 用户改动更新间隔后调用：强制按新间隔重排。 */
    fun reschedule(context: Context) {
        Logger.init(context)
        if (Prefs.autoUpdate(context)) {
            Logger.i("设置已变更，按新间隔重排定时更新")
            AlarmScheduler.scheduleNext(context)
        } else {
            disable(context)
        }
    }
}
