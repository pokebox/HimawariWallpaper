package com.pokebox.himawari8

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 后台自动更新的定时驱动。
 *
 * 为什么不用 WorkManager 周期任务：
 * PeriodicWorkRequest 底层走 JobScheduler，会被 Doze、温控与厂商省电策略任意推迟。
 * 实测设置 15 分钟，实际触发间隔被拉长到 2~8 小时（JobScheduler 里可见
 * "Restricted due to: thermal" 与长时间未满足的 TIMING_DELAY）；加入电池优化白名单
 * 也无法解除——白名单只解开 Doze 的网络与唤醒锁限制，不解 JobScheduler 的调度窗口。
 *
 * AlarmManager 的 allowWhileIdle 闹钟是目前唯一能穿透 Doze 的定时机制，因此改用它驱动：
 * 闹钟到点 → [AlarmReceiver] → 先排下一次、再执行更新（顺序保证链条不会因单次失败而断）。
 */
object AlarmScheduler {

    const val ACTION_TICK = "com.pokebox.himawari8.action.ALARM_TICK"
    private const val REQ_CODE = 0x4849

    private fun tickPendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQ_CODE,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** 是否已获准使用精确闹钟（Android 12 起由 SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM 控制）。 */
    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    /** 排定下一次更新；delayMs 为空时按用户设置的间隔。 */
    fun scheduleNext(context: Context, delayMs: Long? = null) {
        Logger.init(context)
        val minutes = Prefs.intervalMin(context).coerceAtLeast(Prefs.MIN_INTERVAL_MIN).toLong()
        val delay = delayMs ?: (minutes * 60_000L)
        val triggerAt = System.currentTimeMillis() + delay

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = tickPendingIntent(context)

        when {
            // 保活模式：用 setAlarmClock。它被系统当作「用户闹钟」处理，优先级最高，
            // 是实测中唯一有望穿透 ColorOS 拦截的方式；代价是状态栏会显示一个闹钟图标。
            Prefs.keepAlive(context) -> {
                val showPi = PendingIntent.getActivity(
                    context, 1,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showPi), pi)
                Logger.i("已排定用户级闹钟 ${fmt(triggerAt)}（${delay / 60_000} 分钟后）")
            }

            canScheduleExact(context) -> {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                Logger.i("已排定精确闹钟 ${fmt(triggerAt)}（${delay / 60_000} 分钟后）")
            }

            else -> {
                // 无精确闹钟权限：退回窗口闹钟，仍能穿透 Doze，但触发时刻不保证精确
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                Logger.w("无精确闹钟权限，回退窗口闹钟 ${fmt(triggerAt)}（时刻不保证精确）")
            }
        }
        Prefs.setNextAlarmAt(context, triggerAt)
    }

    fun cancel(context: Context) {
        Logger.init(context)
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(tickPendingIntent(context))
        Prefs.setNextAlarmAt(context, 0L)
        Logger.i("已取消定时更新")
    }

    private fun fmt(ms: Long): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))
}
