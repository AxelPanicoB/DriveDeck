package dev.caraalink.update

import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import dev.caraalink.BuildConfig
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.settings.AppSettings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Checks GitHub's latest tagged Release for something newer than this install,
 * downloads its APK asset and hands it to the system installer.
 */
object UpdateChecker {

    private const val OWNER = "AxelPanicoB"
    private const val REPO = "DriveDeck"
    private const val CHANNEL_ID = "app_updates"
    private const val NOTIFICATION_ID = 4
    const val EXTRA_FROM_NOTIFICATION = "dev.caraalink.UPDATE_FROM_NOTIFICATION"

    /** [apkUrl] is null if the release has no `.apk` asset attached (nothing to auto-download). */
    private data class UpdateInfo(val title: String, val htmlUrl: String, val apkUrl: String?, val notes: String = "")

    private fun logger(context: Context) = DiagnosticLogger(context, "update-checker")

    private const val AUTO_EVERY_MS = 2 * 60 * 60 * 1000L
    private var lastAuto = 0L

    /** Called from MainActivity.onResume() -- at most every 2 h, silent unless something newer actually exists. */
    fun checkIfDue(context: Context, fromNotification: Boolean = false) {
        if (fromNotification) return checkNow(context, manual = false)
        if (!AppSettings.updateAutoCheck(context)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastAuto != 0L && now - lastAuto < AUTO_EVERY_MS) return
        lastAuto = now
        checkNow(context, manual = false)
    }

    /** [manual] controls whether a "you're up to date" / error Toast shows; a found update always prompts. */
    fun checkNow(context: Context, manual: Boolean) {
        Thread({
            val result = runCatching { checkLatestRelease() }
            val outcome = result.getOrNull()
            logger(context).log("update check: ${result.exceptionOrNull() ?: outcome ?: "up to date"}")
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                when {
                    result.isFailure -> if (manual) toast(context, "No se pudo buscar actualizaciones: ${result.exceptionOrNull()?.message}")
                    outcome != null -> promptUpdate(context, outcome)
                    manual -> toast(context, "Ya tienes la versión más reciente")
                }
            }
        }, "UpdateChecker").start()
    }

    /**
     * Returns info for a newer tagged release, else null. `/releases/latest`
     * is a hard 404 (not an empty list) when the repo has never had a single
     * Release published. That's "nothing to compare against", not a
     * failure -- treated as up to date, no error surfaced.
     */
    private fun checkLatestRelease(): UpdateInfo? {
        val body = get("https://api.github.com/repos/$OWNER/$REPO/releases/latest") ?: return null
        val json = JSONObject(body)
        val tag = json.getString("tag_name").removePrefix("v")
        if (!isNewer(tag, BuildConfig.VERSION_NAME)) return null
        return UpdateInfo("Actualización disponible: v$tag", json.getString("html_url"), apkAssetUrl(json), plainNotes(json.optString("body")))
    }

    /** The release's notes without Markdown marks, short enough for a dialog. */
    internal fun plainNotes(markdown: String): String {
        val text = markdown.lines()
            .map { it.trim().trimStart('#').trim() }
            .map { if (it.startsWith("- ") || it.startsWith("* ")) "• " + it.substring(2) else it }
            .joinToString("\n")
            .replace("**", "").replace("`", "")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return if (text.length > 1500) text.take(1500).substringBeforeLast('\n') + "\n…" else text
    }

    /** "2.1.10" > "2.1.9"; a test build newer than the latest release isn't offered a downgrade. */
    internal fun isNewer(tag: String, current: String): Boolean {
        val a = tag.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /** First `.apk` asset's direct download URL, or null if the release has none attached. */
    private fun apkAssetUrl(release: JSONObject): String? {
        val assets = release.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            if (asset.getString("name").endsWith(".apk")) return asset.getString("browser_download_url")
        }
        return null
    }

    /** null on a 404 (nothing there to compare against); throws on any other non-2xx. */
    private fun get(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 5000
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        return try {
            when (conn.responseCode) {
                in 200..299 -> conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                404 -> null
                else -> error("HTTP ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun toast(context: Context, text: String) =
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    /**
     * Shows a popup with a Download button when called while the app is in
     * the foreground (the only caller, MainActivity, always passes itself as
     * an Activity context); also raises a notification covering the case
     * where the check landed while the user wasn't looking at the dialog
     * (e.g. they dismissed it, or the screen was off during the auto-check).
     */
    private fun promptUpdate(context: Context, info: UpdateInfo) {
        notify(context, info)
        val activity = context as? android.app.Activity ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle(info.title)
            .setMessage(
                (if (info.notes.isNotEmpty()) info.notes + "\n\n" else "") +
                    if (info.apkUrl != null) "¿Descargar e instalar ahora?" else "Esta versión no tiene APK; se abrirá su página de GitHub.",
            )
            .setPositiveButton("Descargar") { _, _ ->
                if (info.apkUrl != null) downloadAndInstall(context, info.apkUrl, info.title) else openPage(context, info.htmlUrl)
            }
            .setNegativeButton("Después", null)
            .show()
    }

    /**
     * Once after each update: what changed in this version ([R.string.whats_new], written for each
     * release). Not on a fresh install, where the setup explains everything.
     */
    fun showWhatsNewOnce(activity: android.app.Activity) {
        val prefs = activity.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val seen = prefs.getInt("whats_new_seen", 0)
        val current = BuildConfig.VERSION_CODE
        if (seen >= current) return
        prefs.edit().putInt("whats_new_seen", current).apply()
        if (!AppSettings.setupComplete(activity)) return
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(dev.caraalink.R.string.whats_new_title, BuildConfig.VERSION_NAME))
            .setMessage(activity.getString(dev.caraalink.R.string.whats_new))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun openPage(context: Context, url: String) =
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /**
     * Downloads [apkUrl] via DownloadManager (so it survives the dialog
     * closing and shows its own progress notification), then on completion
     * either launches the system package installer directly (if this app
     * already has the "install unknown apps" grant) or sends the user to
     * the one-time system settings screen to grant it -- can't be skipped,
     * Android gates this at the OS level regardless of what permission this
     * app declares.
     */
    private fun downloadAndInstall(context: Context, apkUrl: String, title: String) {
        val dir = File(context.getExternalFilesDir(null), "updates").apply { mkdirs() }
        val dest = File(dir, "update.apk")
        dest.delete()
        val request = DownloadManager.Request(Uri.parse(apkUrl))
            .setTitle(title)
            .setDescription("Descargando actualización de DriveDeck")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(dest))
        val manager = context.getSystemService(DownloadManager::class.java)
        val id = manager.enqueue(request)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return
                context.unregisterReceiver(this)
                // The broadcast itself is untrusted (any app can send it): ask
                // DownloadManager for the real status instead of believing it.
                if (!downloadSucceeded(manager, id) || !dest.exists()) {
                    toast(context, "Falló la descarga de la actualización")
                    return
                }
                // Copy into app-private storage first so nothing can swap the
                // file between the signature check and the installer reading it.
                val verified = File(File(context.cacheDir, "updates").apply { mkdirs() }, "update.apk")
                runCatching { dest.copyTo(verified, overwrite = true) }
                dest.delete()
                if (!isSameAppAndSigner(context, verified)) {
                    verified.delete()
                    logger(context).log("update REJECTED: package name or signing key does not match this install")
                    toast(context, "Actualización rechazada: no está firmada con la llave de esta app")
                    return
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", verified)
                val install = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(install)
            }
        }
        // Context.registerReceiver's 3-arg (flags) overload only exists on API
        // 33+ -- this app's minSdk is 29, so that overload doesn't exist to
        // call at all on older devices (not just a flag value question).
        // ContextCompat backports it correctly across the whole range.
        // EXPORTED is required: ACTION_DOWNLOAD_COMPLETE comes from the
        // downloads provider (another uid), which NOT_EXPORTED would block.
        // That's safe because onReceive trusts nothing in the broadcast.
        androidx.core.content.ContextCompat.registerReceiver(
            context, receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
        )
        logger(context).log("downloading update APK from $apkUrl")
    }

    private fun downloadSucceeded(manager: DownloadManager, id: Long): Boolean =
        manager.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            c.moveToFirst() &&
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
        } ?: false

    /**
     * True only if [apk] is this same package and is signed by every key
     * the installed copy is signed with (its current signer, or a rotated
     * key whose history includes it). Fails closed on anything unreadable.
     */
    private fun isSameAppAndSigner(context: Context, apk: File): Boolean = runCatching { signerMatches(context, apk) }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun signerMatches(context: Context, apk: File): Boolean {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = pm.getPackageInfo(context.packageName, flags).signingInfo ?: return false
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        if (archive.packageName != context.packageName) return false
        val archiveInfo = archive.signingInfo ?: return false

        val mine = installed.apkContentsSigners.map { sha256(it) }.toSet()
        val theirs = buildSet {
            archiveInfo.apkContentsSigners.forEach { add(sha256(it)) }
            if (!archiveInfo.hasMultipleSigners()) {
                archiveInfo.signingCertificateHistory?.forEach { add(sha256(it)) }
            }
        }
        return mine.isNotEmpty() && theirs.containsAll(mine)
    }

    private fun sha256(sig: Signature): String =
        MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun notify(context: Context, info: UpdateInfo) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Actualizaciones", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        // Tapping the notification re-opens the app rather than a browser --
        // MainActivity.onResume() runs checkIfDue() again, which re-shows the
        // download dialog since the same newer version is still out there.
        val intent = Intent(context, context.javaClass).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_FROM_NOTIFICATION, true)
        val pendingIntent = PendingIntent.getActivity(context, NOTIFICATION_ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(dev.caraalink.R.drawable.ic_stat_bridge)
            .setContentTitle(info.title)
            .setSubText(context.getString(dev.caraalink.R.string.made_by))
            .setContentText("Toca para descargar e instalar")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }
}
