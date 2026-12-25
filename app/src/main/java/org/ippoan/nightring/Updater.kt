package org.ippoan.nightring

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import org.ippoan.nightring.core.PhoneState
import org.ippoan.nightring.core.UpdateInfo
import org.ippoan.nightring.core.apkDownloadUrl
import org.ippoan.nightring.core.canInstallNow
import org.ippoan.nightring.core.parseUpdateInfo
import org.ippoan.nightring.core.toHex
import org.ippoan.nightring.core.versionCheckUrl
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/** 6 時間ごとに新しい版を見る。 */
class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        if (!Store(this).autoUpdate) return false
        Updater.run(this) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val ID = 1
        private const val PERIOD_MS = 6 * 60 * 60_000L

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(ID) != null) return
            js.schedule(
                JobInfo.Builder(ID, ComponentName(ctx, UpdateJob::class.java))
                    .setPeriodic(PERIOD_MS).setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build(),
            )
        }
    }
}

/**
 * GitHub Pages の version.json を見て、新しければ APK を入れる (ippoan/chip-remote の Updater が元)。
 * 確認画面なしで入るかは OS が決める。Android 17 は targetSdk 35 以上が条件だが、上げると
 * おやすみモードの方針を端末全体に効かせられず、電話が鳴る保証がなくなるので上げない。通知のタップで入れる。
 */
object Updater {
    private val running = AtomicBoolean(false)

    fun run(context: Context, done: () -> Unit) {
        val ctx = context.applicationContext
        if (!running.compareAndSet(false, true)) return done()
        Thread {
            val status = try {
                update(ctx)
            } catch (e: IOException) {
                Log.w(TAG, "update failed", e); "確認できませんでした: ${e.message}"
            } catch (e: RuntimeException) {
                Log.w(TAG, "update failed", e); "更新に失敗: ${e.message}"
            }
            Store(ctx).updateStatus = status
            running.set(false)
            done()
        }.start()
    }

    private fun update(ctx: Context): String {
        val body = open(versionCheckUrl(System.currentTimeMillis())) { it.inputStream.bufferedReader().readText() }
        val info = parseUpdateInfo(body) ?: throw IOException("version.json の形式が不正です")
        if (info.versionCode <= BuildConfig.VERSION_CODE) return "最新です"
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            Notifications.update(ctx, "新しい版 ${info.versionName} があります。タップして許可してください", Notifications.openMain(ctx))
            return "新しい版 ${info.versionName} があります。「アプリのインストール」を許可してください"
        }
        if (!allowed(ctx)) return "新しい版 ${info.versionName} は、夜間モードと警報の外で入れます"
        val apk = download(ctx, info)
        try {
            if (!allowed(ctx)) return "新しい版 ${info.versionName} は、夜間モードと警報の外で入れます"
            install(ctx, apk)
        } finally {
            apk.delete()
        }
        return "新しい版 ${info.versionName} を入れています"
    }

    private fun allowed(ctx: Context): Boolean {
        val store = Store(ctx)
        val now = System.currentTimeMillis()
        val inCall = (CallHandler.currentState(ctx) ?: PhoneState.IDLE) != PhoneState.IDLE
        return canInstallNow(
            NightController.isOn(ctx) || store.nightApplied, store.alarmActive, inCall, now,
            store.schedule.nextStart(now, ZoneId.systemDefault()),
        )
    }

    private fun <T> open(url: String, read: (HttpURLConnection) -> T): T {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.useCaches = false
            if (conn.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${conn.responseCode}")
            return read(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun download(ctx: Context, info: UpdateInfo): File {
        val file = File(ctx.cacheDir, "update.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        open(apkDownloadUrl(info)) { conn ->
            conn.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                    }
                }
            }
        }
        if (toHex(digest.digest()) != info.sha256) {
            file.delete()
            throw IOException("APK の sha256 が一致しません")
        }
        return file
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            try {
                session.openWrite("night-ring.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // 結果は OS が書き足すので MUTABLE (明示 Intent)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(
                    PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallResultReceiver::class.java), flags).intentSender,
                )
            } catch (e: IOException) {
                session.abandon(); throw e
            } catch (e: RuntimeException) {
                session.abandon(); throw e
            }
        }
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val store = Store(context)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (MainActivity.visible) {
                    context.startActivity(confirm)
                    return
                }
                val pi = PendingIntent.getActivity(
                    context, 1, confirm,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                Notifications.update(context, "タップして新しい版を入れてください", pi)
                store.updateStatus = "通知をタップすると新しい版が入ります"
            }
            PackageInstaller.STATUS_SUCCESS -> store.updateStatus = "更新しました"
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Log.w(TAG, "install failed $status $message")
                store.updateStatus = "更新に失敗しました ($status)"
            }
        }
    }
}
