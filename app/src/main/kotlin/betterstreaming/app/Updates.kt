package betterstreaming.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.work.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** Holt neue Versionen aus den öffentlichen GitHub-Releases. Android nimmt nur APKs mit derselben Signatur an. */
object Updates {
    private const val BASE = "https://github.com/DerkannJa/Better-Streaming/releases/latest/download"
    private const val TAG = "BetterStreaming"

    @Volatile var visible = false
    /** Rückfrage von Android, die erst beim nächsten Öffnen gezeigt werden kann. */
    @Volatile var pending: Intent? = null

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS).setConstraints(online()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("update", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun checkNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<UpdateWorker>().setConstraints(online()).setInitialDelay(1, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniqueWork("update-jetzt", ExistingWorkPolicy.REPLACE, request)
    }

    fun finishPending(context: Context) {
        val question = pending ?: return
        pending = null
        runCatching { context.startActivity(question) }.onFailure { Log.w(TAG, "Rückfrage zum Update", it) }
    }

    // Eine APK ist groß: nur im WLAN laden.
    private fun online() = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

    /** Rückgabe false: später noch einmal, weil die App gerade benutzt wird. */
    internal fun run(context: Context): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) return true
        val latest = open("$BASE/version.txt").use { it.readBytes().decodeToString().trim().toIntOrNull() } ?: return true
        if (latest <= BuildConfig.VERSION_CODE) return true
        if (visible) return false

        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app", 0, -1).use { out ->
                    open("$BASE/better-streaming.apk").use { it.copyTo(out) }
                    session.fsync(out)
                }
                if (visible) { session.abandon(); return false }
                val answer = PendingIntent.getBroadcast(
                    context, id, Intent(context, InstallResult::class.java),
                    // Android trägt das Ergebnis in den Intent ein, deshalb muss er veränderbar sein.
                    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
                )
                session.commit(answer.intentSender)
            }
        } catch (e: IOException) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
        return true
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 15_000
        readTimeout = 30_000
        if (responseCode != 200) throw IOException("Update-Server antwortet mit $responseCode")
        inputStream
    }
}

class UpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = try {
        if (Updates.run(applicationContext)) Result.success() else Result.retry()
    } catch (e: IOException) {
        Log.i("BetterStreaming", "Update verschoben: $e")
        if (runAttemptCount < 3) Result.retry() else Result.success()
    }
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                Updates.pending = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (Updates.visible) Updates.finishPending(context)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Log.w("BetterStreaming", "Update fehlgeschlagen ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}
