package com.pokebox.himawari8

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 应用日志：同时输出到 logcat 与文件，供「日志」页面查看。
 *
 * - logcat：tag = [TAG]，方便 adb 实时抓
 * - 文件：filesDir/logs/app.log，超过 [MAX_FILE_BYTES] 自动滚动为 app.log.1
 * - 内存：环形缓冲最多 [MAX_LINES] 行，供页面秒开显示
 *
 * 线程安全：下载/合成在多线程中进行，所有写入加锁。
 */
object Logger {

    const val TAG = "HimawariWallpaper"
    private const val MAX_LINES = 3000
    private const val MAX_FILE_BYTES = 2L * 1024 * 1024
    private const val FILE_NAME = "app.log"

    private val lock = Any()
    private val buffer = ArrayDeque<String>()
    private var file: File? = null

    /** 在需要打日志前调用一次（幂等）。 */
    fun init(context: Context) {
        synchronized(lock) {
            if (file != null) return
            val dir = File(context.filesDir, "logs")
            if (!dir.exists()) dir.mkdirs()
            file = File(dir, FILE_NAME)
        }
    }

    fun d(msg: String, t: Throwable? = null) = log("D", msg, t)
    fun i(msg: String, t: Throwable? = null) = log("I", msg, t)
    fun w(msg: String, t: Throwable? = null) = log("W", msg, t)
    fun e(msg: String, t: Throwable? = null) = log("E", msg, t)

    /** 分隔线，便于按次更新分段阅读。 */
    fun sep(title: String) = log("I", "────── $title ──────")

    private fun log(level: String, msg: String, t: Throwable? = null) {
        val detail = if (t == null) msg else "$msg | ${t.javaClass.simpleName}: ${t.message}"
        val line = "${ts()} $level $detail"
        Log.d(TAG, line)
        synchronized(lock) {
            buffer.addLast(line)
            while (buffer.size > MAX_LINES) buffer.removeFirst()
            append(line)
        }
    }

    /** 当前全部日志（按时间正序）。 */
    fun snapshot(): String = synchronized(lock) { buffer.joinToString("\n") }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            try {
                file?.writeText("")
            } catch (ignored: Exception) {
            }
        }
    }

    /** 日志文件的绝对路径，便于导出。 */
    fun path(context: Context): String {
        init(context)
        return File(File(context.filesDir, "logs"), FILE_NAME).absolutePath
    }

    private fun append(line: String) {
        try {
            val f = file ?: return
            f.appendText(line + "\n", Charsets.UTF_8)
            if (f.length() > MAX_FILE_BYTES) rotate(f)
        } catch (ignored: Exception) {
        }
    }

    private fun rotate(f: File) {
        try {
            val bak = File(f.parentFile, "$FILE_NAME.1")
            if (bak.exists()) bak.delete()
            f.renameTo(bak)
        } catch (ignored: Exception) {
        }
    }

    private fun ts(): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
}
