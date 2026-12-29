package betterstreaming.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UpdateUi(val step: Step = Step.IDLE, val version: Int = 0, val percent: Int = 0, val problem: String = "") {
    enum class Step { IDLE, CHECKING, CURRENT, AVAILABLE, LOADING, READY, INSTALLING, FAILED }

    val name get() = "0.3.$version"
    val busy get() = step in setOf(Step.CHECKING, Step.LOADING, Step.INSTALLING)
    /** Ob die App fragen soll, noch bevor alles geladen ist. */
    val worthAsking get() = step in setOf(Step.AVAILABLE, Step.LOADING, Step.READY)
    /** Ob es auf dem Hauptbildschirm etwas zu zeigen gibt. */
    val worthShowing get() = step in setOf(Step.AVAILABLE, Step.LOADING, Step.READY, Step.INSTALLING, Step.FAILED)
    val text get() = when (step) {
        Step.IDLE -> problem
        Step.CHECKING -> "Sucht nach Updates"
        Step.CURRENT -> "${BuildConfig.VERSION_NAME} ist aktuell"
        Step.AVAILABLE -> "Version $name verfügbar"
        Step.LOADING -> "Lädt Version $name, $percent %"
        Step.READY -> "Version $name ist bereit"
        Step.INSTALLING -> "Installiert Version $name"
        Step.FAILED -> problem
    }
}

/** Holt neue Versionen aus den öffentlichen GitHub-Releases. Android nimmt nur APKs mit derselben Signatur an. */
object Updates {
    /** OPEN: App ist offen, nur vorbereiten. BACKGROUND: auch installieren. MANUAL: sofort, auch über Mobilfunk. */
    enum class Trigger { OPEN, BACKGROUND, MANUAL }

    private const val BASE = "https://github.com/DerkannJa/Better-Streaming/releases/latest/download"
    private const val TAG = "BetterStreaming"
    const val INSTALL = "betterstreaming.INSTALL"

    @Volatile var visible = false
    /** Der Nutzer wollte installieren und erteilt gerade die Freigabe dafür. */
    @Volatile private var wanted = false
    private val state = MutableStateFlow(UpdateUi())
    val ui: StateFlow<UpdateUi> = state.asStateFlow()

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS).setConstraints(online()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("update", ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Kurz nach dem Verlassen installieren: Dann stört der Neustart der App niemanden. */
    fun afterLeaving(context: Context) {
        val request = OneTimeWorkRequestBuilder<UpdateWorker>().setConstraints(online()).setInitialDelay(15, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("update-jetzt", ExistingWorkPolicy.REPLACE, request)
    }

    fun start(context: Context, trigger: Trigger) {
        val app = context.applicationContext
        val allowed = app.packageManager.canRequestPackageInstalls()
        if (trigger == Trigger.MANUAL && !allowed) { wanted = true; return askForPermission(context) }
        val now = if (wanted && allowed) Trigger.MANUAL else trigger
        wanted = false
        thread(isDaemon = true) {
            // Kurz nach dem Öffnen steht das Netz oft noch nicht: von selbst noch zweimal versuchen.
            for (pause in if (now == Trigger.MANUAL) listOf(0L) else listOf(0L, 10L, 30L)) {
                Thread.sleep(pause * 1000)
                if (pause > 0 && !visible || runCatching { run(app, now) }.isSuccess) break
            }
        }
    }

    fun askForPermission(context: Context) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
    }

    private fun online() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Wirft bei Netzfehlern, damit der Hintergrundlauf es später noch einmal versucht. */
    @Synchronized
    internal fun run(context: Context, trigger: Trigger) {
        val before = state.value
        try {
            if (before.step != UpdateUi.Step.READY) state.value = UpdateUi(UpdateUi.Step.CHECKING)
            val latest = open("$BASE/version.txt").use { it.readBytes().decodeToString().trim().toIntOrNull() }
                ?: throw IOException("Antwort des Update-Servers ist unlesbar")
            if (latest <= BuildConfig.VERSION_CODE) {
                folder(context).listFiles()?.forEach { it.delete() }
                state.value = UpdateUi(UpdateUi.Step.CURRENT)
                return
            }
            val file = File(folder(context), "$latest.apk")
            if (!file.exists()) {
                val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
                if (metered && trigger != Trigger.MANUAL) { state.value = UpdateUi(UpdateUi.Step.AVAILABLE, latest); return }
                load(context, latest, file)
            }
            state.value = UpdateUi(UpdateUi.Step.READY, latest)
            if (installNow(trigger, visible || PlayerService.running || FireService.running || WebCastService.running, context.packageManager.canRequestPackageInstalls(), prefs(context).getInt("bestaetigen", 0) == latest)) {
                install(context, latest, file)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Update", e)
            // Von selbst gesucht: Fehler nur im Gerätemenü zeigen, nicht als Störung auf dem Hauptbildschirm.
            state.value = if (trigger == Trigger.MANUAL) UpdateUi(UpdateUi.Step.FAILED, problem = "Update nicht möglich: ${e.message}")
                else if (before.step == UpdateUi.Step.READY) before
                else UpdateUi(problem = "Letzte Suche nach Updates fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}")
            throw e
        }
    }

    /** [asked]: Android wollte für diese Version schon eine Bestätigung; im Hintergrund käme sie nur wieder. */
    internal fun installNow(trigger: Trigger, visible: Boolean, allowed: Boolean, asked: Boolean) = allowed && when (trigger) {
        Trigger.OPEN -> false
        Trigger.BACKGROUND -> !visible && !asked
        Trigger.MANUAL -> true
    }

    private fun load(context: Context, version: Int, target: File) {
        folder(context).listFiles()?.forEach { it.delete() }
        val part = File(folder(context), "teil")
        state.value = UpdateUi(UpdateUi.Step.LOADING, version)
        val connection = connect("$BASE/better-streaming.apk")
        val total = connection.contentLengthLong
        connection.inputStream.use { input ->
            part.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                var done = 0L
                while (true) {
                    val n = input.read(buffer).takeIf { it >= 0 } ?: break
                    output.write(buffer, 0, n)
                    done += n
                    if (total > 0) state.value = UpdateUi(UpdateUi.Step.LOADING, version, (done * 100 / total).toInt())
                }
                if (total > 0 && done != total) throw IOException("Download unvollständig")
            }
        }
        // Zwischen Versionsabfrage und Download kann schon die nächste Version erschienen sein; älter darf sie nie sein.
        val found = context.packageManager.getPackageArchiveInfo(part.path, 0)
        if (found == null || found.packageName != context.packageName || found.longVersionCode < version) {
            part.delete()
            throw IOException("Datei passt nicht zur App")
        }
        if (!part.renameTo(target)) throw IOException("Kein Speicherplatz")
    }

    private fun install(context: Context, version: Int, file: File) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        state.value = UpdateUi(UpdateUi.Step.INSTALLING, version)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val answer = PendingIntent.getBroadcast(
                    context, id, Intent(context, InstallResult::class.java).putExtra("version", version),
                    // Android trägt das Ergebnis in den Intent ein, deshalb muss er veränderbar sein.
                    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
                )
                session.commit(answer.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** Android will eine Bestätigung. Ist die App zu, erinnert eine Meldung; beim Antippen geht es dort weiter. */
    internal fun confirm(context: Context, version: Int, question: Intent?) {
        state.value = UpdateUi(UpdateUi.Step.READY, version)
        prefs(context).edit { putInt("bestaetigen", version) }
        if (visible && question != null) {
            runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { Log.w(TAG, "Rückfrage", it) }
        } else tell(context, "Update 0.3.$version ist bereit", "Antippen und einmal bestätigen", Intent(INSTALL))
    }

    internal fun failed(version: Int, status: Int, message: String?) {
        state.value = if (status == PackageInstaller.STATUS_FAILURE_ABORTED) UpdateUi(UpdateUi.Step.READY, version)
            else UpdateUi(UpdateUi.Step.FAILED, version, problem = "Installation fehlgeschlagen ($status): ${message ?: "ohne Angabe"}")
    }

    /** Liefert nach einem Update genau einmal den Hinweis für die App. */
    fun news(context: Context): String? {
        val prefs = prefs(context)
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val known = prefs.getInt("gesehen", if (info.lastUpdateTime > info.firstInstallTime) 0 else BuildConfig.VERSION_CODE)
        prefs.edit { putInt("gesehen", BuildConfig.VERSION_CODE) }
        return if (known < BuildConfig.VERSION_CODE) "Aktualisiert auf ${BuildConfig.VERSION_NAME}" else null
    }

    fun mayNotify(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // geprüft in mayNotify
    internal fun tell(context: Context, title: String, text: String, open: Intent = Intent(), id: Int = 1, channel: String = "Updates") {
        if (!mayNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel("updates") // hieß bis 0.3.12 so
        manager.createNotificationChannel(NotificationChannel(channel, channel, NotificationManager.IMPORTANCE_DEFAULT))
        val target = PendingIntent.getActivity(
            context, id, open.setClass(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(id, NotificationCompat.Builder(context, channel).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title).setContentText(text).setContentIntent(target).setAutoCancel(true).build())
    }

    private fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun folder(context: Context) = File(context.cacheDir, "update").apply { mkdirs() }

    private fun connect(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        useCaches = false
        if (responseCode != 200) throw IOException("Update-Server antwortet mit $responseCode")
    }
    private fun open(url: String) = connect(url).inputStream
}

class UpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = try {
        Updates.run(applicationContext, Updates.Trigger.BACKGROUND)
        Result.success()
    } catch (e: Exception) {
        if (runAttemptCount < 3) Result.retry() else Result.success()
    }
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val version = intent.getIntExtra("version", 0)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            @Suppress("DEPRECATION")
            PackageInstaller.STATUS_PENDING_USER_ACTION -> Updates.confirm(context, version, intent.getParcelableExtra(Intent.EXTRA_INTENT))
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Updates.failed(version, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}

/** Läuft in der neuen Version, sobald Android sie eingespielt hat. */
class Updated : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) Updates.tell(context, "Better Streaming aktualisiert", "Jetzt Version ${BuildConfig.VERSION_NAME}")
    }
}
