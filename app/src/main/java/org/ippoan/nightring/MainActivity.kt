package org.ippoan.nightring

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var scroll: ScrollView
    private var changedAt = -NightController.SETTLE_MS

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        scroll = ScrollView(this)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        NightController.sync(this, direct = true)
        UpdateJob.schedule(this)
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = render()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun render() {
        val y = scroll.scrollY
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(48))
        }
        nightSection(root)
        healthSection(root)
        testSection(root)
        settingsSection(root)
        adviceSection(root)
        updateSection(root)
        scroll.removeAllViews()
        scroll.addView(root)
        scroll.post { scroll.scrollTo(0, y) }
    }

    // --- 各欄 ---

    private fun nightSection(root: LinearLayout) {
        val on = NightController.isOn(this)
        root.text(if (on) "夜間モード ON" else "夜間モード OFF", 28f, bold = true)
        val s = store.schedule
        if (s.auto) root.text(if (on) "次の ${hm(s.endMinute)} に切れます" else "次は ${hm(s.startMinute)} に始まります")
        root.button(if (on) "今すぐ OFF にする" else "今すぐ ON にする") {
            NightController.setManual(this, !on, direct = true)
            changedAt = SystemClock.elapsedRealtime()
            render()
            // 反映された後の点検結果を出す
            scroll.postDelayed({ if (!isDestroyed) render() }, NightController.SETTLE_MS + 100)
        }
    }

    private fun healthSection(root: LinearLayout) {
        val items = Health.items(this)
        root.heading("動作の確認")
        val ng = items.count { it.required && !it.ok }
        root.text(
            if (ng == 0) "必要な設定はすべて済んでいます" else "あと $ng 件、設定が必要です",
            color = if (ng == 0) GREEN else RED, bold = true,
        )
        val settled = SystemClock.elapsedRealtime() - changedAt >= NightController.SETTLE_MS
        if (settled && NightController.isOn(this)) Health.ringProblems(this).forEach { root.text("× $it", color = RED) }
        for (item in items) {
            val mark = if (item.ok) "✓" else if (item.required) "×" else "－"
            val color = if (item.ok) GREEN else if (item.required) RED else null
            root.text("$mark ${item.title}" + if (item.required) "" else " (任意)", color = color)
            if (!item.ok) {
                root.text(item.detail, 13f)
                root.button("「${item.title}」を設定") { fix(item) }
            }
        }
    }

    private fun testSection(root: LinearLayout) {
        root.heading("テスト")
        root.button("10秒後にテスト") {
            Timers.set(this, Timer.TEST, System.currentTimeMillis() + 10_000)
            toast("10 秒後に鳴ります。画面をロックして待ってください")
        }
        root.text("本番の確認は、バイブのまま夜間モードを ON にし、別の電話からかけて出ずに切ってください。", 13f)
    }

    private fun settingsSection(root: LinearLayout) {
        val s = store.schedule
        root.heading("設定")
        root.switch("毎日自動で切り替える", s.auto) { store.schedule = s.copy(auto = it); apply() }
        root.button("開始 ${hm(s.startMinute)}") { pickTime(s.startMinute, s.endMinute) { store.schedule = s.copy(startMinute = it) } }
        root.button("終了 ${hm(s.endMinute)}") { pickTime(s.endMinute, s.startMinute) { store.schedule = s.copy(endMinute = it) } }

        val label = root.text("夜間の着信音量 ${store.ringPercent}%")
        root.addView(
            SeekBar(this).apply {
                min = 1; max = 10; progress = store.ringPercent / 10
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                        label.text = "夜間の着信音量 ${value * 10}%"
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) {
                        store.ringPercent = bar.progress * 10
                        NightController.sync(this@MainActivity, direct = true, reapplyVolume = true)
                    }
                })
            },
        )
        root.choice("夜間が終わったら", RestoreMode.entries, store.restoreMode, { it.label }) { store.restoreMode = it }
        root.choice("警報を連続で鳴らす長さ", listOf(5, 10, 15, 30, 60), store.continuousMinutes, { "$it 分" }) {
            store.continuousMinutes = it
        }
        root.text("その後は、止めるまで 5 分おきに 1 分鳴らします。", 13f)
    }

    private fun adviceSection(root: LinearLayout) {
        root.heading("必ず確認してください")
        root.text("伝言メモ・留守番電話", bold = true)
        root.text("端末の伝言メモ (簡易留守録) が応答すると「電話に出た」扱いになり、警報が鳴らないことがあります。電話アプリの設定で伝言メモをオフにしてください。")
        root.text("メーカー独自の省電力", bold = true)
        root.text(Health.makerAdvice())
        root.button("アプリ情報を開く") {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        root.text("知っておくこと", bold = true)
        root.text("・着信を拒否したときも警報が鳴ります (不在と区別できないため)\n・「強制停止」をすると、次にアプリを開くまで切り替えも警報も動きません\n・LINE などのアプリの通話は対象外です")
    }

    private fun updateSection(root: LinearLayout) {
        root.heading("更新")
        root.text("今の版 ${BuildConfig.VERSION_NAME}")
        root.switch("自動で更新する", store.autoUpdate) { store.autoUpdate = it }
        val status = root.text(store.updateStatus, 13f)
        root.button("今すぐ確認") {
            status.text = "確認しています…"
            Updater.run(this) { runOnUiThread { if (!isDestroyed) render() } }
        }
        root.text("夜間モード中・警報中・夜間の開始 30 分前からは入れません。", 13f)
    }

    // --- 操作 ---

    private fun apply() {
        NightController.sync(this, direct = true)
        render()
    }

    private fun fix(item: HealthItem) {
        val p = item.permission
        // 一度も断られていない、または断られても再び尋ねられるなら、その場で尋ねる
        val asked = getPreferences(MODE_PRIVATE)
        if (p != null && checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            (shouldShowRequestPermissionRationale(p) || !asked.getBoolean(p, false))
        ) {
            asked.edit().putBoolean(p, true).apply()
            requestPermissions(arrayOf(p), 1)
        } else {
            item.settings?.let { open(it) }
        }
    }

    private fun open(intent: Intent) = try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }

    private fun pickTime(current: Int, other: Int, save: (Int) -> Unit) {
        TimePickerDialog(this, { _, h, m ->
            val v = h * 60 + m
            if (v == other) toast("開始と終了は別の時刻にしてください") else { save(v); apply() }
        }, current / 60, current % 60, true).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun hm(minute: Int) = "%d:%02d".format(minute / 60, minute % 60)

    // --- 部品 ---

    private fun LinearLayout.text(s: String, size: Float = 16f, color: Int? = null, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = s; textSize = size
            color?.let { setTextColor(it) }
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
        }.also { addView(it) }

    private fun LinearLayout.heading(s: String) {
        text(s, 20f, bold = true).setPadding(0, dp(28), 0, dp(6))
    }

    private fun LinearLayout.button(s: String, onClick: (View) -> Unit) = addView(
        Button(context).apply { text = s; isAllCaps = false; gravity = Gravity.CENTER; setOnClickListener(onClick) },
    )

    private fun LinearLayout.switch(s: String, value: Boolean, onChange: (Boolean) -> Unit) = addView(
        Switch(context).apply {
            text = s; textSize = 16f; isChecked = value
            minHeight = dp(48)
            setOnCheckedChangeListener { _, v -> onChange(v) }
        },
    )

    private fun <T> LinearLayout.choice(title: String, options: List<T>, value: T, label: (T) -> String, save: (T) -> Unit) =
        button("$title: ${label(value)}") {
            AlertDialog.Builder(context).setTitle(title)
                .setSingleChoiceItems(options.map(label).toTypedArray(), options.indexOf(value)) { d, i ->
                    save(options[i]); d.dismiss(); render()
                }.show()
        }

    private companion object {
        val GREEN = Color.rgb(46, 125, 50)
        val RED = Color.rgb(211, 47, 47)
    }
}
