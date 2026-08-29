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
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import java.io.File

/**
 * 设置与主界面。
 *
 * 关键点：联网下载 + 图像解码是耗时操作，一律放到后台线程执行
 * （[updateNow] 起线程，完成后 runOnUiThread 回切刷新），
 * 因此点击「立即更新」时界面不会卡顿，仍可正常滚动与操作。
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

    private lateinit var tvStatus: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnUpdateNow: Button
    private lateinit var ivPreview: ImageView
    private lateinit var spInterval: Spinner
    private lateinit var spLevel: Spinner
    private lateinit var spStyle: Spinner
    private lateinit var swAutoUpdate: SwitchCompat
    private lateinit var swLockScreen: SwitchCompat
    private lateinit var btnBattery: Button

    /** 初始化下拉框时抑制回调，避免一进来就重复排任务 */
    private var initializing = true
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        progressBar = findViewById(R.id.progressBar)
        btnUpdateNow = findViewById(R.id.btnUpdateNow)
        ivPreview = findViewById(R.id.ivPreview)
        spInterval = findViewById(R.id.spInterval)
        spLevel = findViewById(R.id.spLevel)
        spStyle = findViewById(R.id.spStyle)
        swAutoUpdate = findViewById(R.id.swAutoUpdate)
        swLockScreen = findViewById(R.id.swLockScreen)
        btnBattery = findViewById(R.id.btnBattery)

        setupSpinners()
        loadSettings()
        loadPreview()
        refreshStatus()
        applyScheduler()

        btnUpdateNow.setOnClickListener { updateNow() }

        spInterval.onItemSelectedListener = simpleListener { pos ->
            Prefs.setIntervalMin(this, intervalValues[pos])
            applyScheduler()
        }
        spLevel.onItemSelectedListener = simpleListener { pos ->
            Prefs.setLevel(this, levelValues[pos])
        }
        spStyle.onItemSelectedListener = simpleListener { pos ->
            Prefs.setStyle(this, styleValues[pos])
        }
        swAutoUpdate.setOnCheckedChangeListener { _, checked ->
            if (initializing) return@setOnCheckedChangeListener
            Prefs.setAutoUpdate(this, checked)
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
        }
        btnBattery.setOnClickListener { openBatterySettings() }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    // ------------------------------------------------------------------ 逻辑

    /** 立即更新：后台线程执行，UI 立即返回不阻塞。 */
    private fun updateNow() {
        if (updating) return
        updating = true
        setBusy(true)
        tvStatus.text = getString(R.string.status_updating)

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

    // ------------------------------------------------------------------ 控件

    private fun setupSpinners() {
        spInterval.adapter = adapterFor(R.array.interval_labels)
        spLevel.adapter = adapterFor(R.array.level_labels)
        spStyle.adapter = adapterFor(R.array.style_labels)
    }

    private fun adapterFor(arrRes: Int): ArrayAdapter<CharSequence> =
        ArrayAdapter.createFromResource(this, arrRes, android.R.layout.simple_spinner_item)
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    private fun loadSettings() {
        initializing = true
        spInterval.setSelection(intervalValues.indexOf(Prefs.intervalMin(this)).coerceAtLeast(0))
        spLevel.setSelection(levelValues.indexOf(Prefs.level(this)).coerceAtLeast(0))
        spStyle.setSelection(styleValues.indexOf(Prefs.style(this)).coerceAtLeast(0))
        swAutoUpdate.isChecked = Prefs.autoUpdate(this)
        swLockScreen.isChecked = Prefs.setLockScreen(this)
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
