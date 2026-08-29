package com.pokebox.himawari8

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 向日葵8号实时图像客户端（数据源：日本 NICT）。
 *
 * 瓦片地址：
 *   {BASE}/{level}d/550/{YYYY}/{MM}/{DD}/{HHMMSS}_{x}_{y}.png
 *
 * 内存策略：不拼接整张原图（level=20 时达 11000² ≈ 484MB，必然 OOM），
 * 而是先按目标壁纸尺寸算出「源图可见区域 → 目标画布」的映射，
 * 只下载落在可见区域内的瓦片，边下载边缩放绘制到目标 Bitmap，
 * 内存占用约等于一张壁纸 + 若干瓦片。
 */
object HimawariClient {

    private const val BASE = "https://himawari8-dl.nict.go.jp/himawari8/img/D531106"
    private const val LATEST_URL = "$BASE/latest.json"
    private const val TILE = 550
    private const val SLOT_MS = 10 * 60 * 1000L   // 卫星每 10 分钟一拍

    /** 返回最新图像时刻，格式 "yyyy-MM-dd HH:mm:ss"（UTC），失败返回 null。 */
    fun getLatestTime(): String? {
        val body = httpGet(LATEST_URL) ?: return null
        return try {
            val json = JSONObject(String(body, Charsets.UTF_8))
            if (json.has("date")) json.getString("date") else null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 合成指定时刻的全圆盘图，直接输出目标尺寸。
     *
     * @param timeUtc  起始时刻 "yyyy-MM-dd HH:mm:ss"（UTC）
     * @param level    每边瓦片数（1/2/4/8/16/20）
     * @param targetW  目标宽（建议屏宽）
     * @param targetH  目标高（建议屏高）
     * @param style    见 [Prefs.STYLE_FILL] 等
     * @param maxRollback 该时刻无数据时，向前回退的槽位数
     * @return 合成后的 Bitmap；全部失败返回 null
     */
    fun renderFrame(
        timeUtc: String,
        level: Int,
        targetW: Int,
        targetH: Int,
        style: String,
        maxRollback: Int = 6
    ): Bitmap? {
        var d = parse(timeUtc) ?: return null
        floorToSlot(d)
        repeat(maxRollback) {
            val bmp = tryRender(d, level, targetW, targetH, style)
            if (bmp != null) return bmp
            d = Date(d.time - SLOT_MS)
        }
        return null
    }

    // ---------------------------------------------------------------- 内部实现

    private class Job(val x: Int, val y: Int, val src: Rect, val dst: RectF)

    private fun tryRender(date: Date, level: Int, w: Int, h: Int, style: String): Bitmap? {
        val size = level * TILE
        val (srcRect, dstRect) = computeRects(style, size, w, h)
        val scaleX = dstRect.width() / srcRect.width().toFloat()
        val scaleY = dstRect.height() / srcRect.height().toFloat()

        // 1) 计算哪些瓦片落在可见区域内（区域外的直接跳过，不下载）
        val jobs = ArrayList<Job>()
        for (y in 0 until level) {
            for (x in 0 until level) {
                val tx0 = x * TILE
                val ty0 = y * TILE
                val tx1 = tx0 + TILE
                val ty1 = ty0 + TILE

                val sx0 = max(tx0, srcRect.left)
                val sy0 = max(ty0, srcRect.top)
                val sx1 = min(tx1, srcRect.right)
                val sy1 = min(ty1, srcRect.bottom)
                if (sx1 <= sx0 || sy1 <= sy0) continue

                val src = Rect(sx0 - tx0, sy0 - ty0, sx1 - tx0, sy1 - ty0)
                val dst = RectF(
                    dstRect.left + (sx0 - srcRect.left) * scaleX,
                    dstRect.top + (sy0 - srcRect.top) * scaleY,
                    dstRect.left + (sx1 - srcRect.left) * scaleX,
                    dstRect.top + (sy1 - srcRect.top) * scaleY
                )
                jobs.add(Job(x, y, src, dst))
            }
        }
        if (jobs.isEmpty()) return null

        // 2) 并行下载所需瓦片
        val bytes = arrayOfNulls<ByteArray>(jobs.size)
        val pool = Executors.newFixedThreadPool(min(8, jobs.size))
        val futures = jobs.mapIndexed { i, job ->
            pool.submit { bytes[i] = httpGet(tileUrl(date, level, job.x, job.y)) }
        }
        for (f in futures) {
            try {
                f.get()
            } catch (ignored: Exception) {
            }
        }
        pool.shutdown()

        // 3) 任一瓦片缺失即判定该时刻数据不完整，交给回退逻辑
        if (bytes.any { it == null }) return null

        // 4) 边解码边绘制到目标画布
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        for (i in jobs.indices) {
            val data = bytes[i] ?: continue
            val tile = BitmapFactory.decodeByteArray(data, 0, data.size) ?: continue
            canvas.drawBitmap(tile, jobs[i].src, jobs[i].dst, paint)
            tile.recycle()
        }
        return out
    }

    /** 计算「源图可见区域」与「目标画布区域」的对应关系。 */
    private fun computeRects(style: String, size: Int, w: Int, h: Int): Pair<Rect, RectF> {
        return when (style) {
            Prefs.STYLE_FIT -> {
                // 完整显示：整幅源图缩到能放进屏幕，居中，留黑边
                val s = min(w.toFloat() / size, h.toFloat() / size)
                val dw = size * s
                val dh = size * s
                Rect(0, 0, size, size) to
                    RectF((w - dw) / 2f, (h - dh) / 2f, (w - dw) / 2f + dw, (h - dh) / 2f + dh)
            }

            Prefs.STYLE_STRETCH -> {
                // 拉伸铺满：整幅源图拉伸到屏幕，不保持比例
                Rect(0, 0, size, size) to RectF(0f, 0f, w.toFloat(), h.toFloat())
            }

            Prefs.STYLE_CENTER -> {
                // 原始大小居中：按 1:1 取中心区域
                val cw = min(size, w)
                val ch = min(size, h)
                Rect((size - cw) / 2, (size - ch) / 2, (size - cw) / 2 + cw, (size - ch) / 2 + ch) to
                    RectF((w - cw) / 2f, (h - ch) / 2f, (w - cw) / 2f + cw, (h - ch) / 2f + ch)
            }

            else -> {
                // FILL：等比放大到铺满屏幕，超出部分居中裁剪
                val s = max(w.toFloat() / size, h.toFloat() / size)
                val vw = w / s   // 源图中可见宽度
                val vh = h / s   // 源图中可见高度
                val left = ((size - vw) / 2f).toInt()
                val top = ((size - vh) / 2f).toInt()
                val right = min(size, (left + ceil(vw)).toInt())
                val bottom = min(size, (top + ceil(vh)).toInt())
                Rect(left, top, right, bottom) to RectF(0f, 0f, w.toFloat(), h.toFloat())
            }
        }
    }

    private fun tileUrl(date: Date, level: Int, x: Int, y: Int): String {
        val d = fmt(date, "yyyy/MM/dd")
        val t = fmt(date, "HHmmss")
        return "$BASE/${level}d/$TILE/$d/${t}_${x}_${y}.png"
    }

    private fun fmt(date: Date, pattern: String): String =
        SimpleDateFormat(pattern, Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(date)

    private fun parse(s: String): Date? = try {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse(s)
    } catch (e: Exception) {
        null
    }

    /** 对齐到 10 分钟槽位（秒/毫秒归零）。 */
    private fun floorToSlot(d: Date) {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = d }
        cal.set(Calendar.MILLISECOND, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MINUTE, (cal.get(Calendar.MINUTE) / 10) * 10)
        d.time = cal.timeInMillis
    }

    /** 简单的 GET 请求；非 200 或异常均返回 null。 */
    private fun httpGet(url: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "HimawariWallpaper/1.0")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            conn.inputStream.use { it.readBytes() }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
