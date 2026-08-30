package com.pokebox.himawari8

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    private lateinit var swKeepAlive: SwitchCompat
    private lateinit var swLockScreen: SwitchCompat
    private lateinit var btnBattery: Button
    private lateinit var btnViewLog: Button
    private lateinit var etProxy: EditText
    private lateinit var tvNextUpdate: TextView
    private lateinit var tvAlarmPerm: TextView
    private lateinit var btnAlarmPerm: Button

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
        swKeepAlive = findViewById(R.id.swKeepAlive)
        swLockScreen = findViewById(R.id.swLockScreen)
        btnBattery = findViewById(R.id.btnBattery)
        btnViewLog = findViewById(R.id.btnViewLog)
        etProxy = findViewById(R.id.etProxy)
        tvNextUpdate = findViewById(R.id.tvNextUpdate)
        tvAlarmPerm = findViewById(R.id.tvAlarmPerm)
        btnAlarmPerm = findViewById(R.id.btnAlarmPerm)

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
            // 间隔变更要按新值重排；不能用 enable()，那会认为「已排定」而跳过
            Scheduler.reschedule(this)
            refreshNextUpdate()
            // 常驻服务内部定时器也要按新间隔重排（onStartCommand 会重设）
            applyKeepAlive()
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
        swKeepAlive.setOnCheckedChangeListener { _, checked ->
            if (initializing) return@setOnCheckedChangeListener
            Prefs.setKeepAlive(this, checked)
            Logger.i("常驻保活服务 = $checked")
            applyKeepAlive()
            Toast.makeText(
                this,
                if (checked) "已开启常驻保活服务" else "已关闭常驻保活服务",
                Toast.LENGTH_SHORT
            ).show()
        }
        swLockScreen.setOnCheckedChangeListener { _, checked ->
            if (initializing) return@setOnCheckedChangeListener
            Prefs.setLockScreen(this, checked)
            Logger.i("同时设锁屏 = $checked")
        }
        btnBattery.setOnClickListener { openBatterySettings() }
        btnAlarmPerm.setOnClickListener { openExactAlarmSettings() }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        // 回到前台时复查一次：若闹钟逾期未触发则自愈重排并补更
        applyScheduler()
        refreshAlarmPermission()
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

    /**
     * 复查定时更新状态。
     * [Scheduler.enable] 返回 true 表示「尚未排定」或「闹钟逾期未触发」，此时补一次更新。
     */
    private fun applyScheduler() {
        val needUpdate = if (Prefs.autoUpdate(this)) {
            Scheduler.enable(this)
        } else {
            Scheduler.disable(this)
            false
        }
        refreshNextUpdate()
        applyKeepAlive()
        if (needUpdate && !updating) {
            Logger.i("检测到需要补一次更新，立即执行")
            updateNow()
        }
    }

    /** 按开关启停常驻前台服务；Android 13+ 需先拿到通知权限。 */
    private fun applyKeepAlive() {
        val on = Prefs.autoUpdate(this) && Prefs.keepAlive(this)
        if (!on) {
            WallpaperForegroundService.stop(this)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Logger.i("请求通知权限（常驻服务需要）")
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY
            )
            return // 等用户决定后再启动，避免在授权前白启动
        }
        WallpaperForegroundService.start(this)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFY) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            Logger.i("通知权限结果 = $granted")
            applyKeepAlive()
        }
    }

    /** 显示下一次自动更新的时刻，让「自动更新到底排没排上」一目了然。 */
    private fun refreshNextUpdate() {
        val next = Prefs.nextAlarmAt(this)
        tvNextUpdate.text = when {
            !Prefs.autoUpdate(this) -> getString(R.string.next_update_off)
            next <= 0L -> getString(R.string.next_update_unknown)
            else -> {
                val diffMin = (next - System.currentTimeMillis()) / 60_000L
                if (diffMin < 0) getString(R.string.next_update_overdue)
                else getString(R.string.next_update_at, fmtTime(next), diffMin)
            }
        }
    }

    /** 无精确闹钟权限时提示用户授权（只打开系统设置页，不代其改动）。 */
    private fun refreshAlarmPermission() {
        val granted = AlarmScheduler.canScheduleExact(this)
        tvAlarmPerm.visibility = if (granted) View.GONE else View.VISIBLE
        btnAlarmPerm.visibility = if (granted) View.GONE else View.VISIBLE
        if (!granted) Logger.w("缺少精确闹钟权限，定时更新将退化为不精确模式")
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        .setData(Uri.parse("package:$packageName"))
                )
                return
            } catch (ignored: Exception) {
            }
        }
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (ignored: Exception) {
        }
    }

    private fun fmtTime(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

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
        swKeepAlive.isChecked = Prefs.keepAlive(this)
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

    private companion object {
        const val REQ_NOTIFY = 2001
    }
}
