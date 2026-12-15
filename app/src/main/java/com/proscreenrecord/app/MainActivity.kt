package com.proscreenrecord.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import android.content.res.ColorStateList
import android.net.Uri
import android.provider.Settings
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var nav: BottomNavigationView
    private lateinit var pageRecord: View
    private lateinit var pageGallery: View
    private lateinit var pageSettings: View
    private lateinit var timer: TextView
    private lateinit var btnRecord: ImageView
    private lateinit var btnPause: MaterialButton
    private lateinit var adapter: GalleryAdapter
    private var seenDone = -1
    private var lastUiState = -1
    private var askedOverlay = false

    private val projLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == RESULT_OK && data != null) {
            val i = Intent(this, RecordService::class.java)
                .setAction(RecordService.ACTION_START)
                .putExtra(RecordService.EXTRA_CODE, res.resultCode)
                .putExtra(RecordService.EXTRA_DATA, data)
            startForegroundService(i)
            if (Prefs.goHome(this)) {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } else {
            toast(T.t("cancelled"))
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (Prefs.audio(this) != Prefs.A_NONE && r[Manifest.permission.RECORD_AUDIO] == false) toast(T.t("need_mic"))
        askProjection()
    }

    private val tick = object : Runnable {
        override fun run() { refreshRecordUi(); handler.postDelayed(this, 250) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        T.en = Prefs.lang(this) == "en"
        setContentView(R.layout.activity_main)

        nav = findViewById(R.id.nav)
        pageRecord = findViewById(R.id.pageRecord)
        pageGallery = findViewById(R.id.pageGallery)
        pageSettings = findViewById(R.id.pageSettings)
        timer = findViewById(R.id.timer)
        btnRecord = findViewById(R.id.btnRecord)
        btnPause = findViewById(R.id.btnPause)

        nav.setOnItemSelectedListener { item -> showTab(item.itemId); true }

        btnRecord.setOnClickListener { onRecordTap() }
        findViewById<View>(R.id.btnCheck).setOnClickListener { showCheck() }
        btnPause.setOnClickListener {
            val act = if (RecState.state == RecState.PAUSED) RecordService.ACTION_RESUME else RecordService.ACTION_PAUSE
            startService(Intent(this, RecordService::class.java).setAction(act))
        }

        findViewById<TextView>(R.id.langToggle).setOnClickListener {
            T.en = !T.en
            Prefs.setLang(this, if (T.en) "en" else "bm")
            applyTexts()
        }

        setupGroups()
        setupGallery()
        Store.cleanParts(this)
        applyTexts()
        showTab(R.id.tab_record)
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
        if (pageGallery.visibility == View.VISIBLE) loadGallery()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    private fun showTab(id: Int) {
        pageRecord.visibility = if (id == R.id.tab_record) View.VISIBLE else View.GONE
        pageGallery.visibility = if (id == R.id.tab_gallery) View.VISIBLE else View.GONE
        pageSettings.visibility = if (id == R.id.tab_settings) View.VISIBLE else View.GONE
        if (id == R.id.tab_gallery) loadGallery()
    }

    // ------------------------------------------------------------------ record

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun onRecordTap() {
        when (RecState.state) {
            RecState.IDLE -> {
                val need = mutableListOf<String>()
                if (Prefs.audio(this) != Prefs.A_NONE && !granted(Manifest.permission.RECORD_AUDIO))
                    need.add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS))
                    need.add(Manifest.permission.POST_NOTIFICATIONS)
                if (Prefs.floating(this) && !Settings.canDrawOverlays(this) && !askedOverlay) {
                    askedOverlay = true
                    AlertDialog.Builder(this)
                        .setMessage(T.t("float_q"))
                        .setPositiveButton(T.t("open_settings")) { _, _ ->
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        }
                        .setNegativeButton(T.t("skip")) { _, _ -> onRecordTap() }
                        .show()
                    return
                }
                if (need.isEmpty()) askProjection() else permLauncher.launch(need.toTypedArray())
            }
            RecState.SAVING -> {}
            else -> startService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_STOP))
        }
    }

    private fun askProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun refreshRecordUi() {
        val st = RecState.state
        timer.text = when (st) {
            RecState.COUNTDOWN -> RecState.countdownLeft.toString()
            RecState.SAVING -> "…"
            else -> RecState.fmt(RecState.elapsedMs())
        }
        timer.visibility = if (st == RecState.IDLE) View.INVISIBLE else View.VISIBLE
        timer.setTextColor(getColor(if (st == RecState.RECORDING) R.color.rec else R.color.text))

        if (st != lastUiState) {
            lastUiState = st
            btnRecord.setBackgroundResource(if (st == RecState.IDLE) R.drawable.rec_idle else R.drawable.rec_active)
            btnPause.visibility = if (st == RecState.RECORDING || st == RecState.PAUSED) View.VISIBLE else View.INVISIBLE
        }
        btnPause.text = T.t(if (st == RecState.PAUSED) "resume" else "pause")
        btnPause.setIconResource(if (st == RecState.PAUSED) R.drawable.ic_play else R.drawable.ic_pause)

        if (seenDone != RecState.doneCounter) {
            seenDone = RecState.doneCounter
            if (pageGallery.visibility == View.VISIBLE) loadGallery()
        }
    }

    // ------------------------------------------------------------------ settings

    private fun bindValues(groupId: Int, ids: List<Int>, values: List<Int>, current: Int, onPick: (Int) -> Unit) {
        val g = findViewById<MaterialButtonToggleGroup>(groupId)
        g.check(ids[values.indexOf(current).coerceAtLeast(0)])
        g.addOnButtonCheckedListener { _, id, checked -> if (checked) onPick(values[ids.indexOf(id)]) }
    }

    private fun bind(groupId: Int, ids: List<Int>, current: Int, onPick: (Int) -> Unit) {
        val g = findViewById<MaterialButtonToggleGroup>(groupId)
        g.check(ids[current.coerceIn(0, ids.size - 1)])
        g.addOnButtonCheckedListener { _, id, checked -> if (checked) onPick(ids.indexOf(id)) }
    }

    private fun setupGroups() {
        findViewById<MaterialSwitch>(R.id.swFloat).apply {
            isChecked = Prefs.floating(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setFloating(this@MainActivity, on); askedOverlay = false }
        }
        findViewById<MaterialSwitch>(R.id.swMute).apply {
            isChecked = Prefs.mute(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setMute(this@MainActivity, on) }
        }
        findViewById<MaterialSwitch>(R.id.swHide).apply {
            isChecked = Prefs.hideDot(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setHideDot(this@MainActivity, on) }
        }
        findViewById<EditText>(R.id.edOvText).apply {
            setText(Prefs.overlayText(this@MainActivity))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    Prefs.setOverlayText(this@MainActivity, e?.toString() ?: "")
                }
            })
        }
        bind(R.id.grpOvPos, listOf(R.id.pTop, R.id.pMid, R.id.pBot), Prefs.overlayPos(this)) {
            Prefs.setOverlayPos(this, it)
        }
        bindValues(R.id.grpQuality, listOf(R.id.qNative, R.id.q4k, R.id.q1080, R.id.q720), listOf(0, 3, 1, 2), Prefs.quality(this)) {
            Prefs.setQuality(this, it)
        }
        bind(R.id.grpFps, listOf(R.id.f30, R.id.f60), if (Prefs.fps(this) == 60) 1 else 0) {
            Prefs.setFps(this, if (it == 1) 60 else 30)
        }
        val cds = listOf(0, 3, 5)
        bind(R.id.grpCountdown, listOf(R.id.c0, R.id.c3, R.id.c5), cds.indexOf(Prefs.countdown(this)).coerceAtLeast(0)) {
            Prefs.setCountdown(this, cds[it])
        }
        bind(R.id.grpAfter, listOf(R.id.afHome, R.id.afStay), if (Prefs.goHome(this)) 0 else 1) {
            Prefs.setGoHome(this, it == 0)
        }
    }

    private fun applyTexts() {
        findViewById<TextView>(R.id.langToggle).text = if (T.en) "EN | BM" else "BM | EN"
        nav.menu.findItem(R.id.tab_record).title = T.t("tab_record")
        nav.menu.findItem(R.id.tab_gallery).title = T.t("tab_gallery")
        nav.menu.findItem(R.id.tab_settings).title = T.t("tab_settings")

        fun set(id: Int, k: String) { findViewById<TextView>(id).text = T.t(k) }
        set(R.id.btnCheck, "check"); set(R.id.swFloat, "float"); set(R.id.lblOvText, "ov_text"); set(R.id.lblOvPos, "ov_pos")
        set(R.id.pTop, "top"); set(R.id.pMid, "mid"); set(R.id.pBot, "bottom")
        findViewById<EditText>(R.id.edOvText).hint = T.t("ov_hint"); set(R.id.swHide, "hide_dot"); set(R.id.swMute, "mute")
        set(R.id.lblQuality, "quality"); set(R.id.qNative, "q_native")
        findViewById<Button>(R.id.q4k).text = "4K"; findViewById<Button>(R.id.q1080).text = "1080p"; findViewById<Button>(R.id.q720).text = "720p"
        set(R.id.lblFps, "fps")
        findViewById<Button>(R.id.f30).text = "30"; findViewById<Button>(R.id.f60).text = "60"
        set(R.id.lblCountdown, "countdown"); set(R.id.c0, "off")
        findViewById<Button>(R.id.c3).text = "3s"; findViewById<Button>(R.id.c5).text = "5s"
        set(R.id.lblAfter, "after"); set(R.id.afHome, "af_home"); set(R.id.afStay, "af_stay")
        findViewById<TextView>(R.id.version).text = T.t("version") + " " + BuildConfig.VERSION_NAME
        findViewById<TextView>(R.id.empty).text = T.t("empty")
        lastUiState = -1
        refreshRecordUi()
        if (::adapter.isInitialized) loadGallery()
    }

    // ------------------------------------------------------------------ gallery

    private fun setupGallery() {
        adapter = GalleryAdapter(this, object : GalleryAdapter.Actions {
            override fun play(f: File) {
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java).putExtra("path", f.path))
            }
            override fun save(f: File) {
                io.execute {
                    val ok = Store.saveToPhone(this@MainActivity, f)
                    runOnUiThread { toast(T.t(if (ok) "saved_phone" else "failed")); loadGallery() }
                }
            }
            override fun share(f: File) = Store.share(this@MainActivity, f)
            override fun rename(f: File) = askRename(f)
            override fun delete(f: File) {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(T.t("delete_q"))
                    .setPositiveButton(T.t("delete")) { _, _ -> Store.delete(this@MainActivity, f); loadGallery() }
                    .setNegativeButton(T.t("cancel"), null)
                    .show()
            }
        })
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
    }

    private fun askRename(f: File) {
        val input = EditText(this).apply {
            setText(f.name.removeSuffix(".mp4"))
            setSelectAllOnFocus(true)
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(this)
            .setTitle(T.t("rename"))
            .setView(box)
            .setPositiveButton(T.t("ok")) { _, _ ->
                if (Store.rename(this, f, input.text.toString()) == null) toast(T.t("name_used"))
                loadGallery()
            }
            .setNegativeButton(T.t("cancel"), null)
            .show()
    }

    private fun loadGallery() {
        val files = Store.list(this)
        adapter.submit(files, Prefs.savedSet(this))
        findViewById<TextView>(R.id.empty).visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        val total = files.sumOf { it.length() }
        findViewById<TextView>(R.id.galInfo).text = String.format(T.t("count"), files.size, Store.sizeText(total))
    }

    // ------------------------------------------------------------------ check

    private var checkDialog: AlertDialog? = null

    private fun showCheck() {
        checkDialog?.dismiss()
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val micOk = granted(Manifest.permission.RECORD_AUDIO)
        val notifOk = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
        val floatOk = Settings.canDrawOverlays(this)
        val noiseHw = android.media.audiofx.NoiseSuppressor.isAvailable() ||
            android.media.audiofx.AcousticEchoCanceler.isAvailable()
        val real = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(real)
        val shortSide = minOf(real.widthPixels, real.heightPixels)
        val longSide = maxOf(real.widthPixels, real.heightPixels)
        val (w4, _) = ScreenRecorder.fitSize(2160, (2160L * longSide / shortSide).toInt())
        val ok4k = w4 >= 2160
        val free = filesDir.usableSpace

        fun row(label: String, ok: Boolean, note: String? = null, fix: (() -> Unit)? = null) {
            val tv = TextView(this).apply {
                text = (if (ok) "✓  " else "✗  ") + label + (note?.let { "  ·  $it" } ?: "")
                setTextColor(getColor(if (ok) R.color.accent else R.color.rec))
                textSize = 16f
                setPadding(0, pad / 2, 0, pad / 2)
                if (!ok && fix != null) setOnClickListener { checkDialog?.dismiss(); fix() }
            }
            box.addView(tv)
        }
        val askMic = { permLauncherCheck.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        row(T.t("c_mic"), micOk, fix = askMic)
        row(T.t("c_phone"), micOk, fix = askMic)
        row(T.t("c_noise"), micOk, if (noiseHw) null else "app", askMic)
        row(T.t("c_float"), floatOk) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        row(T.t("c_notif"), notifOk) {
            if (Build.VERSION.SDK_INT >= 33) permLauncherCheck.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        row(T.t("c_4k"), ok4k, if (ok4k) null else "max ${w4}p")
        row(T.t("c_space"), free > 1_000_000_000L, String.format(T.t("free"), Store.sizeText(free)))
        if (!(micOk && notifOk && floatOk)) {
            box.addView(TextView(this).apply {
                text = T.t("tap_fix"); setTextColor(getColor(R.color.muted)); textSize = 13f
                setPadding(0, pad / 2, 0, 0)
            })
        }
        checkDialog = AlertDialog.Builder(this)
            .setTitle(T.t("check_title"))
            .setView(box)
            .setPositiveButton(T.t("ok"), null)
            .show()
    }

    private val permLauncherCheck = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        showCheck()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        adapter.shutdown()
        io.shutdown()
    }
}
