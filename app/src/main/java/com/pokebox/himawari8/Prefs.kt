package com.pokebox.himawari8

import android.content.Context
import androidx.core.content.edit

/** 应用配置（SharedPreferences）。 */
object Prefs {

    private const val FILE = "himawari_prefs"
    private const val K_INTERVAL = "interval_min"
    private const val K_LEVEL = "level"
    private const val K_STYLE = "style"
    private const val K_AUTO = "auto_update"
    private const val K_LOCK = "set_lock"
    private const val K_STATUS = "last_status"
    private const val K_PROXY = "proxy"
    private const val K_MODE = "wallpaper_mode"

    /** 壁纸铺法（是否固定单屏 / 随桌面翻页横移） */
    const val MODE_SINGLE = "SINGLE"   // 固定单屏：完整居中，不随桌面翻页横移
    const val MODE_FULL = "FULL"       // 全尺寸：随桌面翻页横移（原行为，可滚动多页）

    /** 填充方式，语义同 ImageView.ScaleType */
    const val STYLE_FILL = "FILL"        // 等比铺满，居中裁剪
    const val STYLE_FIT = "FIT"          // 完整显示，居中，可能留黑边
    const val STYLE_STRETCH = "STRETCH"  // 拉伸铺满，不保持比例
    const val STYLE_CENTER = "CENTER"    // 原始大小，居中裁剪

    /** Android WorkManager 周期任务最短间隔（分钟） */
    const val MIN_INTERVAL_MIN = 15

    private fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun intervalMin(c: Context): Int = sp(c).getInt(K_INTERVAL, 60)
    fun setIntervalMin(c: Context, v: Int) = sp(c).edit { putInt(K_INTERVAL, v) }

    fun level(c: Context): Int = sp(c).getInt(K_LEVEL, 4)
    fun setLevel(c: Context, v: Int) = sp(c).edit { putInt(K_LEVEL, v) }

    fun style(c: Context): String = sp(c).getString(K_STYLE, STYLE_FIT) ?: STYLE_FIT
    fun setStyle(c: Context, v: String) = sp(c).edit { putString(K_STYLE, v) }

    fun autoUpdate(c: Context): Boolean = sp(c).getBoolean(K_AUTO, true)
    fun setAutoUpdate(c: Context, v: Boolean) = sp(c).edit { putBoolean(K_AUTO, v) }

    fun setLockScreen(c: Context): Boolean = sp(c).getBoolean(K_LOCK, false)
    fun setLockScreen(c: Context, v: Boolean) = sp(c).edit { putBoolean(K_LOCK, v) }

    fun lastStatus(c: Context): String = sp(c).getString(K_STATUS, "尚未更新") ?: "尚未更新"
    fun setLastStatus(c: Context, v: String) = sp(c).edit { putString(K_STATUS, v) }

    /** 壁纸铺法：默认单屏固定（完整居中、不跨页）。 */
    fun mode(c: Context): String = sp(c).getString(K_MODE, MODE_SINGLE) ?: MODE_SINGLE
    fun setMode(c: Context, v: String) = sp(c).edit { putString(K_MODE, v) }

    /**
     * 手动指定的 HTTP 代理，格式 "host:port"（如 192.168.1.5:7897）。
     * 留空表示不强制代理，交由系统自动检测。
     */
    fun proxy(c: Context): String = sp(c).getString(K_PROXY, "") ?: ""
    fun setProxy(c: Context, v: String) = sp(c).edit { putString(K_PROXY, v.trim()) }
}
