package com.pokebox.himawari8

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import java.io.File
import java.io.FileOutputStream

/**
 * 壁纸更新流程（供界面「立即更新」与后台周期任务共用）。
 *
 * 注意：[run] 是阻塞操作（联网 + 解码），必须在非主线程调用；
 * 界面侧由 MainActivity 起线程执行，后台侧由 WorkManager 的 Worker 执行。
 */
object WallpaperUpdater {

    @Volatile
    var lastStatus: String = "尚未更新"
        private set

    /** 壁纸目标尺寸：优先用系统建议尺寸，取不到时退回屏幕像素。 */
    fun targetSize(context: Context): Pair<Int, Int> {
        val wm = WallpaperManager.getInstance(context)
        var w = wm.desiredMinimumWidth
        var h = wm.desiredMinimumHeight
        if (w <= 0 || h <= 0) {
            val dm = context.resources.displayMetrics
            w = dm.widthPixels
            h = dm.heightPixels
        }
        return w to h
    }

    /** 执行一次完整更新：取最新时刻 → 合成 → 设为壁纸 → 存预览。 */
    fun run(context: Context): Boolean {
        var ok = false
        var status: String
        try {
            val time = HimawariClient.getLatestTime()
            if (time == null) {
                status = "失败：无法获取最新图像时刻"
            } else {
                val (w, h) = targetSize(context)
                val bmp = HimawariClient.renderFrame(
                    timeUtc = time,
                    level = Prefs.level(context),
                    targetW = w,
                    targetH = h,
                    style = Prefs.style(context)
                )
                if (bmp == null) {
                    status = "失败：图像下载失败（该时刻无数据）"
                } else {
                    applyWallpaper(context, bmp)
                    savePreview(context, bmp)
                    bmp.recycle()
                    status = "成功 · 卫星时刻 $time UTC"
                    ok = true
                }
            }
        } catch (e: Exception) {
            status = "失败：${e.message ?: e.javaClass.simpleName}"
        }

        lastStatus = status
        Prefs.setLastStatus(context, status)
        return ok
    }

    private fun applyWallpaper(context: Context, bmp: Bitmap) {
        val wm = WallpaperManager.getInstance(context)
        wm.setBitmap(bmp)
        if (Prefs.setLockScreen(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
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
        } catch (ignored: Exception) {
            // 预览失败不影响壁纸本身
        }
    }

    const val PREVIEW_FILE = "preview.jpg"
}
