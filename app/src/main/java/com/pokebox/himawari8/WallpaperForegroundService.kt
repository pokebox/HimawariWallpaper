package com.pokebox.himawari8

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * 常驻前台服务：为激进 ROM 兜底的定时更新通道。
 *
 * 为什么需要它（一加12 / ColorOS 上的完整排查结论）：
 * 1) WorkManager 周期任务走 JobScheduler：15 分钟间隔被 Doze/温控拉长到 2~8 小时。
 * 2) 改用 AlarmManager.setExactAndAllowWhileIdle：闹钟能排进系统（dumpsys alarm 可见
 *    RTC_WAKEUP 条目），但到点后系统根本不派发广播——「定时闹钟到点」恒为 0 次。
 *    电池白名单、USE_EXACT_ALARM 权限、豁免桶全部就位也无效，属 ROM 定制层拦截。
 * 3) 仅靠前台服务保进程 + AlarmManager：进程确实活下来了，闹钟依旧不派发。
 * 4) 仅靠前台服务 + Handler.postDelayed：Handler 不是唤醒源，设备深度睡眠时 CPU 挂起，
 *    postDelayed 不会唤醒设备，只会延后到下次唤醒才补跑（实测 15 分钟延时 17 分钟未执行）。
 *
 * 因此最终方案：前台服务保进程 + PARTIAL_WAKE_LOCK 让 CPU 不落入深度睡眠 + Handler 定时。
 * 整条链路不依赖 ROM 的闹钟派发，完全由应用自己控制。
 *
 * 代价：持续持有唤醒锁会略微增加耗电（CPU 无法进入最深睡眠）。
 * 用户可在设置里关闭此开关，退回纯闹钟模式（省电，但在激进 ROM 上可能不触发）。
 */
class WallpaperForegroundService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null

    private val tick = object : Runnable {
        override fun run() {
            Thread {
                try {
                    WallpaperUpdater.run(applicationContext)
                } catch (e: Exception) {
                    Logger.e("常驻服务更新异常", e)
                }
            }.start()
            handler.postDelayed(this, intervalMs())
            Logger.i("常驻服务已排定下一次：${intervalMs() / 60_000} 分钟后")
        }
    }

    override fun onCreate() {
        super.onCreate()
        Logger.init(this)
        Logger.i("常驻服务 onCreate")
        try {
            startForeground(NOTIFY_ID, buildNotification())
        } catch (e: Exception) {
            Logger.e("启动前台服务失败（可能受后台启动限制）", e)
            stopSelf()
            return
        }
        acquireWakeLock()
        // 顺带确保闹钟也排着（某些 ROM 上闹钟能生效，双保险）
        if (Prefs.autoUpdate(this)) Scheduler.enable(this)
        handler.postDelayed(tick, intervalMs())
        Logger.i("常驻服务已启动，间隔 ${intervalMs() / 60_000} 分钟")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Logger.i("常驻服务 onStartCommand，间隔 ${intervalMs() / 60_000} 分钟")
        acquireWakeLock()
        // 重排内部定时器，让间隔改动立即生效
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, intervalMs())
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        releaseWakeLock()
        Logger.i("常驻服务 onDestroy")
        super.onDestroy()
    }

    /**
     * 持有 PARTIAL_WAKE_LOCK，避免 CPU 落入深度睡眠导致 Handler 定时被无限延后。
     * 屏幕与网络仍可关闭，因此额外耗电有限。
     */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "himawari8:tick").apply {
                acquire()
            }
            Logger.i("已获取唤醒锁，保证定时不被深度睡眠推迟")
        }.onFailure {
            Logger.w("获取唤醒锁失败，定时可能被延后", it)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                Logger.i("已释放唤醒锁")
            }
        }
        wakeLock = null
    }

    private fun intervalMs(): Long =
        Prefs.intervalMin(this).coerceAtLeast(Prefs.MIN_INTERVAL_MIN) * 60_000L

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        createChannel()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notify_keepalive_text))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notify_channel_name),
                NotificationManager.IMPORTANCE_MIN
            ).apply { setShowBadge(false) }
            nm.createNotificationChannel(ch)
        }
    }

    companion object {
        private const val CHANNEL_ID = "wallpaper_keepalive"
        private const val NOTIFY_ID = 1001

        fun start(context: Context) {
            if (!Prefs.keepAlive(context)) return
            val i = Intent(context, WallpaperForegroundService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
            } catch (e: Exception) {
                Logger.w("启动常驻服务失败（后台启动限制），忽略", e)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, WallpaperForegroundService::class.java))
            }
        }
    }
}
