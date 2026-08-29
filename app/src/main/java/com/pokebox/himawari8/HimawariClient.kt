package com.pokebox.himawari8

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.ConnectivityManager
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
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
 *
 * 每一步都会写入 [Logger]，可在「日志」页面看到 URL、HTTP 状态码、耗时与异常。
 */
object HimawariClient {

    private const val BASE = "https://himawari8-dl.nict.go.jp/himawari8/img/D531106"
    private const val LATEST_URL = "$BASE/latest.json"
    private const val TILE = 550
    private const val SLOT_MS = 10 * 60 * 1000L   // 卫星每 10 分钟一拍
    private const val TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"

    /** 国际链路丢包较重，超时给得宽松一些 */
    private const val CONNECT_TIMEOUT = 25_000
    private const val READ_TIMEOUT = 45_000

    /** 每批并行下载的瓦片数：用来限制内存，避免一次缓存全部瓦片字节 */
    private const val CHUNK = 16

    /** 本次请求使用的代理；为 null 表示直连。由 [prepare] 设置。 */
    @Volatile
    private var proxy: Proxy? = null

    /**
     * 每次联网前调用：确定使用哪个代理。
     *
     * 优先用户在设置里手填的 [Prefs.proxy]（格式 host:port）；
     * 否则退回系统代理（JVM 属性 → ConnectivityManager 的默认代理）。
     */
    fun prepare(context: Context) {
        proxy = resolveProxy(context)
        Logger.i("联网方式 = ${proxy?.let { "代理 ${it.address()}" } ?: "直连"}")
    }

    private fun resolveProxy(context: Context): Proxy? {
        // 1) 用户手填
        val manual = Prefs.proxy(context)
        if (manual.isNotBlank()) {
            val parts = manual.split(":")
            val port = parts.getOrNull(1)?.trim()?.toIntOrNull()
            if (parts[0].isNotBlank() && port != null) {
                Logger.i("使用手动代理 $manual")
                return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(parts[0].trim(), port))
            }
            Logger.w("手动代理格式不正确（应为 host:port），已忽略：$manual")
        }

        // 2) JVM 系统属性（系统给网络配置代理时 ConnectivityManager 会写入）
        val host = System.getProperty("https.proxyHost") ?: System.getProperty("http.proxyHost")
        val port = (System.getProperty("https.proxyPort") ?: System.getProperty("http.proxyPort"))
            ?.toIntOrNull()
        if (!host.isNullOrBlank() && port != null && port > 0) {
            Logger.i("检测到系统代理 $host:$port")
            return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
        }

        // 3) API 28+ 系统默认代理（getDefaultProxy 返回的是 ProxyInfo，需转成 java.net.Proxy）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = context.getSystemService(ConnectivityManager::class.java)?.defaultProxy
            val h = info?.host
            val pt = info?.port ?: 0
            if (!h.isNullOrBlank() && pt > 0) {
                Logger.i("使用系统默认代理 $h:$pt")
                return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(h, pt))
            }
        }
        return null
    }

    /**
     * 获取最新图像时刻，格式 "yyyy-MM-dd HH:mm:ss"（UTC）。
     *
     * 失败会重试 [retries] 次（线性退避），每次都把 HTTP 状态码 / 异常写进日志，
     * 便于区分是 DNS 失败、连接超时、还是服务端返回非 200。
     */
    fun getLatestTime(retries: Int = 3): String? {
        Logger.d("开始获取最新图像时刻 url=$LATEST_URL")
        repeat(retries) { attempt ->
            val r = httpGet(LATEST_URL)
            when {
                r.bytes != null -> {
                    Logger.i("latest.json 成功 code=${r.code} 字节=${r.bytes.size} 耗时=${r.ms}ms")
                    return try {
                        val json = JSONObject(String(r.bytes, Charsets.UTF_8))
                        val date = if (json.has("date")) json.getString("date") else null
                        if (date.isNullOrBlank()) {
                            Logger.w("latest.json 缺少 date 字段，原始内容=${String(r.bytes, Charsets.UTF_8)}")
                            null
                        } else {
                            Logger.i("解析到最新时刻 = $date")
                            date
                        }
                    } catch (e: Exception) {
                        Logger.e("latest.json JSON 解析失败", e)
                        null
                    }
                }

                r.code != 0 -> Logger.w(
                    "latest.json 第 ${attempt + 1}/$retries 次失败 HTTP=${r.code} 耗时=${r.ms}ms"
                )

                else -> Logger.w(
                    "latest.json 第 ${attempt + 1}/$retries 次异常 ${r.errorText} 耗时=${r.ms}ms"
                )
            }
            if (attempt < retries - 1) {
                try {
                    Thread.sleep(800L * (attempt + 1))
                } catch (ignored: InterruptedException) {
                }
            }
        }
        Logger.e("latest.json 连续 $retries 次均未成功")
        return null
    }

    /**
     * latest.json 不可用时的兜底：用设备当前 UTC 时间推算所在 10 分钟槽位。
     * 卫星约每 10 分钟出一图，配合 [renderFrame] 的回退逻辑通常仍能拿到有效帧。
     */
    fun currentSlotTime(): String {
        val d = Date()
        floorToSlot(d)
        val s = format(d, TIME_PATTERN)
        Logger.i("改用设备时钟推算槽位 = $s（UTC）")
        return s
    }

    /**
     * 合成指定时刻的全圆盘图，直接输出目标尺寸。
     *
     * 若该时刻瓦片不全（服务端尚未发布），按 Python 版逻辑向前回退一个 10 分钟槽位重试，
     * 最多 [maxRollback] 次。
     *
     * @param timeUtc  起始时刻 "yyyy-MM-dd HH:mm:ss"（UTC）
     * @param level    每边瓦片数（1/2/4/8/16/20）
     * @param targetW  目标宽（建议屏宽）
     * @param targetH  目标高（建议屏高）
     * @param style    见 [Prefs.STYLE_FILL] 等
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
        // 注意：先收敛成非空 Date 再放进 repeat 的 lambda，
        // 否则 nullable var 被 lambda 捕获后无法智能转换。
        val start = parse(timeUtc)
        if (start == null) {
            Logger.e("无法解析时刻字符串：$timeUtc")
            return null
        }
        var d: Date = start
        floorToSlot(d)

        repeat(maxRollback) { i ->
            val stamp = format(d, TIME_PATTERN)
            if (i > 0) Logger.i("回退尝试 ${i + 1}/$maxRollback：改用上一槽位 $stamp")
            val bmp = tryRender(d, level, targetW, targetH, style)
            if (bmp != null) {
                Logger.i("合成完成 输出=${bmp.width}×${bmp.height} 使用时刻=$stamp")
                return bmp
            }
            d = Date(d.time - SLOT_MS)
        }
        Logger.e("连续 $maxRollback 个槽位均无可用的完整图像")
        return null
    }

    // ---------------------------------------------------------------- 内部实现

    private class Job(val x: Int, val y: Int, val src: Rect, val dst: RectF)

    private class HttpResult(
        val code: Int,          // HTTP 状态码，0 表示请求根本没走到响应阶段
        val bytes: ByteArray?,  // 仅 200 时非空
        val errorText: String?, // 异常摘要
        val ms: Long            // 耗时
    )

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
        if (jobs.isEmpty()) {
            Logger.w("可见区域为空，无需下载（style=$style size=$size 目标=${w}×${h}）")
            return null
        }

        Logger.i(
            "准备合成 时刻=${format(date, TIME_PATTERN)} level=$level " +
                "源图=${size}×${size} 目标=${w}×${h} style=$style " +
                "可见区=(${srcRect.left},${srcRect.top},${srcRect.right},${srcRect.bottom}) " +
                "需下载瓦片=${jobs.size}/${level * level}"
        )
        Logger.d("瓦片 URL 示例：${tileUrl(date, level, jobs[0].x, jobs[0].y)}")

        // 2) 分块下载 + 边下边绘制：内存只保留一批瓦片，
        //    否则 level=20 时 400 块的字节数组同时驻留会吃掉数百 MB。
        val t0 = System.currentTimeMillis()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val pool = Executors.newFixedThreadPool(min(CHUNK, jobs.size))
        var firstFail: String? = null

        try {
            for (start in jobs.indices step CHUNK) {
                val end = min(jobs.size, start + CHUNK)
                val chunk = (start until end).toList()
                val results = arrayOfNulls<HttpResult>(chunk.size)

                val futures = chunk.mapIndexed { k, i ->
                    pool.submit {
                        results[k] = httpGet(tileUrl(date, level, jobs[i].x, jobs[i].y))
                    }
                }
                for (f in futures) {
                    try {
                        f.get()
                    } catch (ignored: Exception) {
                    }
                }

                var chunkOk = true
                for (k in chunk.indices) {
                    val i = chunk[k]
                    val r = results[k]
                    val data = r?.bytes

                    if (data == null) {
                        val why = when {
                            r == null -> "未执行"
                            r.code != 0 -> "HTTP=${r.code}"
                            else -> r.errorText ?: "未知"
                        }
                        chunkOk = false
                        if (firstFail == null) {
                            firstFail = "瓦片(${jobs[i].x},${jobs[i].y}) $why url=${tileUrl(date, level, jobs[i].x, jobs[i].y)}"
                        }
                        continue
                    }

                    val tile = BitmapFactory.decodeByteArray(data, 0, data.size)
                    if (tile == null) {
                        Logger.w("瓦片(${jobs[i].x},${jobs[i].y}) 解码失败")
                        chunkOk = false
                        if (firstFail == null) firstFail = "瓦片(${jobs[i].x},${jobs[i].y}) 解码失败"
                        continue
                    }
                    canvas.drawBitmap(tile, jobs[i].src, jobs[i].dst, paint)
                    tile.recycle()
                }

                Logger.i("瓦片进度 $end/${jobs.size} 耗时=${System.currentTimeMillis() - t0}ms")

                if (!chunkOk) {
                    Logger.w("该时刻图像不完整，首个失败：$firstFail")
                    out.recycle()
                    return null
                }
            }
        } finally {
            pool.shutdown()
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
                val right = min(size, left + ceil(vw).toInt())
                val bottom = min(size, top + ceil(vh).toInt())
                Rect(left, top, right, bottom) to RectF(0f, 0f, w.toFloat(), h.toFloat())
            }
        }
    }

    private fun tileUrl(date: Date, level: Int, x: Int, y: Int): String {
        val d = format(date, "yyyy/MM/dd")
        val t = format(date, "HHmmss")
        return "$BASE/${level}d/$TILE/$d/${t}_${x}_${y}.png"
    }

    private fun format(date: Date, pattern: String): String =
        SimpleDateFormat(pattern, Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(date)

    private fun parse(s: String): Date? = try {
        SimpleDateFormat(TIME_PATTERN, Locale.US)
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

    /**
     * GET 请求。非 200 或出现异常都不抛，而是把状态码 / 异常摘要返回给调用方记录。
     */
    private fun httpGet(url: String): HttpResult {
        val t0 = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        return try {
            val p = proxy
            conn = (if (p != null) URL(url).openConnection(p) else URL(url).openConnection())
                as HttpURLConnection
            conn.connectTimeout = CONNECT_TIMEOUT
            conn.readTimeout = READ_TIMEOUT
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "HimawariWallpaper/1.0")
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                HttpResult(code, null, null, System.currentTimeMillis() - t0)
            } else {
                val bytes = conn.inputStream.use { it.readBytes() }
                HttpResult(code, bytes, null, System.currentTimeMillis() - t0)
            }
        } catch (e: Exception) {
            HttpResult(0, null, "${e.javaClass.simpleName}: ${e.message}", System.currentTimeMillis() - t0)
        } finally {
            conn?.disconnect()
        }
    }
}
