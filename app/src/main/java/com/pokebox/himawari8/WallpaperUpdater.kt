package com.pokebox.himawari8

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import java.io.File
import java.io.FileOutputStream

/**
 * 壁纸更新流程（供界面「立即获取最新图像」与后台周期任务共用）。
 *
 * 注意：[run] 是阻塞操作（联网 + 解码），必须在非主线程调用；
 * 界面侧由 MainActivity 起线程执行，后台侧由 WorkManager 的 Worker 执行。
 *
 * 全过程写入 [Logger]，可在「日志」页面回看。
 */
object WallpaperUpdater {

    const val PREVIEW_FILE = "preview.jpg"

    @Volatile
    var lastStatus: String = "尚未更新"
        private set

    /**
     * 壁纸目标尺寸，取决于 [Prefs.mode]：
     * - MODE_SINGLE（单屏固定）：返回恰好一屏的真实屏幕像素，配合 applyWallpaper()
     *   里的 suggestDesiredDimensions 把壁纸锁成单屏、固定不随桌面翻页横移，图像完整居中。
     * - MODE_FULL（全尺寸滚动）：返回系统为桌面多页滚动预留的可视区
     *   （WallpaperManager.desiredMinimumWidth/Height，多数机型约为屏幕宽 2 倍），
     *   即原行为——壁纸比屏幕宽，翻页时横向平移、横跨多页。
     */
    fun targetSize(context: Context): Pair<Int, Int> {
        val dm = context.resources.displayMetrics
        if (Prefs.mode(context) == Prefs.MODE_FULL) {
            val wm = WallpaperManager.getInstance(context)
            var w = wm.desiredMinimumWidth
            var h = wm.desiredMinimumHeight
            if (w <= 0 || h <= 0) {
                w = dm.widthPixels
                h = dm.heightPixels
            }
            return w to h
        }
        // 单屏：恰好一屏的真实像素
        return dm.widthPixels to dm.heightPixels
    }

    /** 执行一次完整更新：取最新时刻 → 合成 → 设为壁纸 → 存预览。 */
    fun run(context: Context): Boolean {
        Logger.init(context)
        Logger.sep("开始一次更新")

        var ok = false
        var status: String
        try {
            // 先确定联网方式（手动代理 / 系统代理 / 直连）
            HimawariClient.prepare(context)

            val (w, h) = targetSize(context)
            Logger.i("目标壁纸尺寸 = ${w}×${h}")

            // 1) 取最新时刻：优先 latest.json，失败则退回设备时钟推算的 10 分钟槽位
            var time = HimawariClient.getLatestTime()
            if (time == null) {
                Logger.w("latest.json 不可用，改用设备时钟推算的槽位继续尝试")
                time = HimawariClient.currentSlotTime()
            }

            // 2) 合成（内部含按 10 分钟槽位回退）
            val level = Prefs.level(context)
            val style = Prefs.style(context)
            val bmp = HimawariClient.renderFrame(
                timeUtc = time,
                level = level,
                targetW = w,
                targetH = h,
                style = style
            )

            if (bmp == null) {
                status = "失败：图像下载失败（已回退多个槽位仍无数据，详见日志）"
            } else {
                applyWallpaper(context, bmp)
                savePreview(context, bmp)
                bmp.recycle()
                status = "成功 · 卫星时刻 $time UTC"
                ok = true
            }
        } catch (e: Exception) {
            Logger.e("更新过程抛出异常", e)
            status = "失败：${e.message ?: e.javaClass.simpleName}"
        }

        lastStatus = status
        Prefs.setLastStatus(context, status)
        Logger.i("更新结束 结果=${if (ok) "成功" else "失败"} 状态=$status")
        return ok
    }

    private fun applyWallpaper(context: Context, bmp: Bitmap) {
        val wm = WallpaperManager.getInstance(context)
        val single = Prefs.mode(context) == Prefs.MODE_SINGLE
        if (single) {
            // 关键：把桌面壁纸可视区锁定为「恰好一屏」，关闭翻页时的横向滚动/横跨多页。
            // 这是 Android 框架提供的标准做法（minSdk 24 已原生支持）；个别定制 launcher
            // 可能忽略该建议，但 AOSP / Google 桌面 / 多数国产 ROM 均生效。
            try {
                wm.suggestDesiredDimensions(bmp.width, bmp.height)
                Logger.i("已请求锁死壁纸为单屏 ${bmp.width}×${bmp.height}（关闭跨页滚动）")
            } catch (e: Exception) {
                Logger.w("suggestDesiredDimensions 调用失败（不致命，部分启动器会忽略）", e)
            }
        } else {
            Logger.i("全尺寸模式：保持桌面翻页横移（不锁定单屏），壁纸 ${bmp.width}×${bmp.height}")
        }
        Logger.i("设为桌面壁纸 ${bmp.width}×${bmp.height}")
        wm.setBitmap(bmp)
        if (Prefs.setLockScreen(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Logger.i("同时设为锁屏壁纸")
            wm.setBitmap(bmp, null, true, WallpaperManager.FLAG_LOCK)
        }
    }

    /** 保存一张缩略图，供设置界面预览最近一次生效的壁纸。 */
    private fun savePreview(context: Context, bmp: Bitmap) {
        try {
            val maxW = 480
            val scale = maxW.toFloat() / bmp.width
            val preview = Bitmap.createScaledBitmap(bmp, maxW, (bmp.height * scale).toInt(), true)
            FileOutputStream(File(context.filesDir, PREVIEW_FILE)).use {
                preview.compress(Bitmap.CompressFormat.JPEG, 85, it)
            }
            preview.recycle()
            Logger.d("已保存预览图 ${preview.width}×${preview.height}")
        } catch (e: Exception) {
            Logger.w("保存预览图失败", e)
        }
    }
}
