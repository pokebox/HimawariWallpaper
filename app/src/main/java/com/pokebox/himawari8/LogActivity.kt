package com.pokebox.himawari8

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 日志页面：实时展示 [Logger] 收集的全部日志。
 *
 * 调试「无法获取最新图像时刻」这类问题时，在这里可以直接看到
 * 每一步请求的 URL、HTTP 状态码、耗时与异常类型。
 *
 * 滚动策略：默认跟随底部（最新日志在下方）；用户手动上翻后暂停跟随，
 * 翻回底部附近自动恢复。滚动一律用 scrollTo 按像素定位，
 * 不用 fullScroll(FOCUS_DOWN) —— 日志 TextView 可长按选中（可聚焦），
 * fullScroll 会聚焦它并把内容拉回顶部。
 */
class LogActivity : AppCompatActivity() {

    private lateinit var tvLog: TextView
    private lateinit var scroll: ScrollView
    private val handler = Handler(Looper.getMainLooper())
    private var autoScroll = true

    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log)

        Logger.init(this)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        toolbar.title = getString(R.string.title_log)
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        toolbar.setNavigationOnClickListener { finish() }

        tvLog = findViewById(R.id.tvLog)
        scroll = findViewById(R.id.scrollLog)

        applySystemBarsPadding(findViewById(R.id.root))

        findViewById<Button>(R.id.btnClear).setOnClickListener {
            Logger.clear()
            refresh()
            Toast.makeText(this, R.string.log_cleared, Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnCopy).setOnClickListener { copyLog() }
        findViewById<Button>(R.id.btnRefresh).setOnClickListener { refresh() }

        // 只有用户手动触摸时才重新判定是否跟随底部，
        // 程序自动滚动不会误判成「用户上翻」。
        scroll.setOnTouchListener { _, _ ->
            scroll.post { updateAutoScroll() }
            false
        }

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        handler.postDelayed(refresher, REFRESH_MS)
    }

    override fun onPause() {
        handler.removeCallbacks(refresher)
        super.onPause()
    }

    private fun refresh() {
        val text = Logger.snapshot().ifBlank { getString(R.string.log_empty) }
        if (tvLog.text.toString() != text) {
            tvLog.text = text
        }
        if (autoScroll) scrollToBottom()
    }

    /** 直接按像素滚到底部，避免焦点导致跳回顶部。 */
    private fun scrollToBottom() {
        scroll.post {
            val child = scroll.getChildAt(0) ?: return@post
            val maxY = (child.measuredHeight - scroll.measuredHeight).coerceAtLeast(0)
            scroll.scrollTo(0, maxY)
        }
    }

    /** 用户松手后：离底部近则继续跟随，否则暂停跟随。 */
    private fun updateAutoScroll() {
        val child = scroll.getChildAt(0) ?: return
        val distanceToBottom = child.measuredHeight - (scroll.scrollY + scroll.measuredHeight)
        autoScroll = distanceToBottom < BOTTOM_TOLERANCE_PX
    }

    private fun copyLog() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("himawari_log", Logger.snapshot()))
        Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show()
    }

    /** 让根布局避开状态栏与导航栏（Android 15+ 边到边必需）。 */
    private fun applySystemBarsPadding(root: View) {
        val initTop = root.paddingTop
        val initBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(v.paddingLeft, initTop + bars.top, v.paddingRight, initBottom + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private companion object {
        const val REFRESH_MS = 1000L
        const val BOTTOM_TOLERANCE_PX = 120
    }
}
