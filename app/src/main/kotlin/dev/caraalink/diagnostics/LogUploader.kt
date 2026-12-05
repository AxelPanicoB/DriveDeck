package dev.caraalink.diagnostics

import android.content.Context
import android.os.Build
import dev.caraalink.BuildConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * "Enviar registros": sends the (redacted) logs zip to DriveDeck's relay (tools/logs-worker), which hands it to
 * the maintainer with a short code. The driver quotes that code on Facebook. Nothing else leaves the phone.
 */
object LogUploader {
    private const val URL_LOGS = "https://drivedeck-logs.axeliacloude.workers.dev/logs"

    /** Blocking. The code (DD-XXXX) to quote. */
    fun upload(context: Context): Result<String> = runCatching {
        val zip = DiagnosticLogger(context, "app").zipAllLogs()
        val conn = URL(URL_LOGS).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setFixedLengthStreamingMode(zip.length())
            conn.setRequestProperty("content-type", "application/zip")
            conn.setRequestProperty("x-model", "${Build.MANUFACTURER} ${Build.MODEL}")
            conn.setRequestProperty("x-android", Build.VERSION.RELEASE)
            conn.setRequestProperty("x-version", BuildConfig.VERSION_NAME)
            conn.outputStream.use { out -> zip.inputStream().use { it.copyTo(out) } }
            val status = conn.responseCode
            val body = (if (status in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            check(status in 200..299) { "HTTP $status $body".take(200) }
            JSONObject(body).getString("code")
        } finally {
            conn.disconnect()
            zip.delete()
        }
    }
}
