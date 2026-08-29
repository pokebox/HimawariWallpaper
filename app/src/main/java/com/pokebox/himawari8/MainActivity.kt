package com.pokebox.himawari8

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File

/**
 * 设置与主界面。
 *
 * 关键点：
 * - 联网下载 + 图像解码一律放后台线程（[updateNow]），完成后 runOnUiThread 回切，界面不卡顿。
 * - 根布局按 WindowInsets 下移，避开状态栏与导航栏（Android 15+ 强制边到边，不做适配会被遮挡）。
 */
class MainActivity : AppCompatActivity() {

    private val intervalValues = intArrayOf(15, 30, 60, 120, 360)
    private val levelValues = intArrayOf(1, 2, 4, 8, 16, 20)
    private val styleValues = arrayOf(
        Prefs.STYLE_FILL,
        Prefs.STYLE_FIT,
        Prefs.STYLE_STRETCH,
        Prefs.STYLE_CENTER
    )
    private val modeValues = arrayOf(
        Prefs.MODE_SINGLE,
        Prefs.MODE_FULL
    )

    private lateinit var tvStatus: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnUpdateNow: Button
    private lateinit var ivPreview: ImageView
    private lateinit var spInterval: Spinner
    private lateinit var spLevel: Spinner
    private lateinit var spStyle: Spinner
    private lateinit var spMode: Spinner
    private lateinit var swAutoUpdate: SwitchCompat
    private lateinit var swLockScreen: SwitchCompat
    private lateinit var btnBattery: Button
    private lateinit var btnViewLog: Button
    private lateinit var etProxy: EditText

    /** 初始化下拉框时抑制回调，避免一进来就重复排任务 */
    private var initializing = true
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        Logger.init(this)
        Logger.sep("主界面启动")

        tvStatus = findViewById(R.id.tvStatus)
        progressBar = findViewById(R.id.progressBar)
        btnUpdateNow = findViewById(R.id.btnUpdateNow)
        ivPreview = findViewById(R.id.ivPreview)
        spInterval = findViewById(R.id.spInterval)
        spLevel = findViewById(R.id.spLevel)
        spStyle = findViewById(R.id.spStyle)
        spMode = findViewById(R.id.spMode)
        swAutoUpdate = findViewById(R.id.swAutoUpdate)
        swLockScreen = findViewById(R.id.swLockScreen)
        btnBattery = findViewById(R.id.btnBattery)
        btnViewLog = findViewById(R.id.btnViewLog)
        etProxy = findViewById(R.id.etProxy)

        etProxy.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val v = etProxy.text.toString().trim()
                Prefs.setProxy(this, v)
                Logger.i("设置 HTTP 代理 = ${v.ifBlank { "（留空，自动检测）" }}")
            }
        }

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        toolbar.title = getString(R.string.app_name)

        // 避开状态栏 / 导航栏 / 挖孔
        applySystemBarsPadding(findViewById(R.id.root))

        setupSpinners()
        loadSettings()
        loadPreview()
        refreshStatus()
        applyScheduler()

        btnUpdateNow.setOnClickListener { updateNow() }
        btnViewLog.setOnClickListener {
            startActivity(Intent(this, LogActivity::class.java))
        }

        spInterval.onItemSelectedListener = simpleListener { pos ->
            val min = intervalValues[pos]
            Prefs.setIntervalMin(this, min)
            Logger.i("设置更新间隔 = $min 分钟")
            applyScheduler()
        }
        spLevel.onItemSelectedListener = simpleListener { pos ->
            val lv = levelValues[pos]
            Prefs.setLevel(this, lv)
            Logger.i("设置清晰度 level = $lv（${lv * 550}×${lv * 550}）")
        }
        spStyle.onItemSelectedListener = simpleListener { pos ->
            Prefs.setStyle(this, styleValues[pos])
            Logger.i("设置填充方式 = ${styleValues[pos]}")
        }
        spMode.onItemSelectedListener = simpleListener { pos ->
            Prefs.setMode(this, modeValues[pos])
            Logger.i("设置壁纸铺法 = ${modeValues[pos]}")
        }
        swAutoUpdate.setOnCheckedChangeListener { _, checked ->
            if (initializing) return@setOnCheckedChangeListener
            Prefs.setAutoUpdate(this, checked)
            Logger.i("自动更新 = $checked")
            applyScheduler()
            Toast.makeText(
                this,
                if (checked) "已开启自动更新" else "已关闭自动更新",
                Toast.LENGTH_SHORT
            ).show()
        }
        swLockScreen.setOnCheckedChangeListener { _, checked ->
            if (initializing) return@setOnCheckedChangeListener
            Prefs.setLockScreen(this, checked)
            Logger.i("同时设锁屏 = $checked")
        }
        btnBattery.setOnClickListener { openBatterySettings() }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    // ------------------------------------------------------------------ 逻辑

    /** 立即获取最新图像：后台线程执行，UI 立即返回不阻塞。 */
    private fun updateNow() {
        if (updating) return
        updating = true
        setBusy(true)
        tvStatus.text = getString(R.string.status_updating)
        // 用户可能没让输入框失焦，这里再兜底保存一次，确保本次就用上
        Prefs.setProxy(this, etProxy.text.toString().trim())
        Logger.sep("手动触发：立即获取最新图像")

        Thread {
            val ok = WallpaperUpdater.run(applicationContext)
            runOnUiThread {
                updating = false
                setBusy(false)
                refreshStatus()
                loadPreview()
                Toast.makeText(
                    this,
                    if (ok) R.string.toast_ok else R.string.toast_fail,
                    Toast.LENGTH_SHORT
                ).show()
                if (!ok) {
                    tvStatus.text = WallpaperUpdater.lastStatus
                }
            }
        }.start()
    }

    private fun setBusy(busy: Boolean) {
        progressBar.visibility = if (busy) View.VISIBLE else View.GONE
        btnUpdateNow.isEnabled = !busy
    }

    private fun refreshStatus() {
        tvStatus.text = Prefs.lastStatus(this)
    }

    private fun loadPreview() {
        val f = File(filesDir, WallpaperUpdater.PREVIEW_FILE)
        if (!f.exists()) return
        val bmp = BitmapFactory.decodeFile(f.absolutePath)
        if (bmp != null) ivPreview.setImageBitmap(bmp)
    }

    private fun applyScheduler() {
        if (Prefs.autoUpdate(this)) Scheduler.enable(this) else Scheduler.disable(this)
    }

    /** 引导用户把本应用加入电池优化白名单，避免周期任务被系统休眠掐断。 */
    private fun openBatterySettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName"))
                )
                return
            } catch (ignored: Exception) {
            }
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (ignored: Exception) {
            }
        }
    }

    /** 让根布局避开状态栏、导航栏与挖孔区域。 */
    private fun applySystemBarsPadding(root: View) {
        val initTop = root.paddingTop
        val initBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(v.paddingLeft, initTop + bars.top, v.paddingRight, initBottom + bars.bottom)
            Logger.d("窗口边距 systemBars top=${bars.top} bottom=${bars.bottom}")
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    // ------------------------------------------------------------------ 控件

    private fun setupSpinners() {
        spInterval.adapter = adapterFor(R.array.interval_labels)
        spLevel.adapter = adapterFor(R.array.level_labels)
        spStyle.adapter = adapterFor(R.array.style_labels)
        spMode.adapter = adapterFor(R.array.mode_labels)
    }

    private fun adapterFor(arrRes: Int): ArrayAdapter<CharSequence> =
        ArrayAdapter.createFromResource(this, arrRes, android.R.layout.simple_spinner_item)
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    private fun loadSettings() {
        initializing = true
        spInterval.setSelection(intervalValues.indexOf(Prefs.intervalMin(this)).coerceAtLeast(0))
        spLevel.setSelection(levelValues.indexOf(Prefs.level(this)).coerceAtLeast(0))
        spStyle.setSelection(styleValues.indexOf(Prefs.style(this)).coerceAtLeast(0))
        spMode.setSelection(modeValues.indexOf(Prefs.mode(this)).coerceAtLeast(0))
        swAutoUpdate.isChecked = Prefs.autoUpdate(this)
        swLockScreen.isChecked = Prefs.setLockScreen(this)
        etProxy.setText(Prefs.proxy(this))
        initializing = false
    }

    private fun simpleListener(onPick: (Int) -> Unit) =
        object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (initializing) return
                onPick(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
}
