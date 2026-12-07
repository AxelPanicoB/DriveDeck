package dev.caraalink.settings

import android.content.Context
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * "Mi carro" in one file the driver keeps wherever they want (Drive, a computer...): every car with its profile,
 * fuel, services, plate, dates, policy and invoices. Nothing is uploaded by us; the app only writes the file the
 * driver picked, and reads the one they pick to restore.
 *
 * A zip: backup.json (the preferences) and files/policy/..., files/service/... (copies of the PDFs and photos).
 * Restoring replaces what is there now. The file is untrusted when it comes back: only known names are read,
 * with size limits.
 */
object Backup {
    private const val FORMAT = 1
    private const val JSON = "backup.json"
    private val DIRS = listOf("policy", "service")
    private val PROFILE_KEY = Regex("^(cars|car_current|car_(brand|model|paint)(_\\d+)?)$")
    private val GARAGE_PREFS = Regex("^garage(_\\d+)?$")
    private val FILE_ENTRY = Regex("^files/(policy|service)(/car_\\d+)?/[A-Za-z0-9_.-]{1,80}$")
    private const val MAX_ENTRIES = 1_000
    private const val MAX_TOTAL = 200L * 1024 * 1024
    private const val MAX_JSON = 8L * 1024 * 1024

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "DriveDeck-respaldo-" + android.text.format.DateFormat.format("yyyy-MM-dd", now) + ".zip"

    fun write(context: Context, out: OutputStream) {
        val json = JSONObject().put("format", FORMAT)
        val profile = JSONObject()
        PreferenceManager.getDefaultSharedPreferences(context).all.forEach { (k, v) -> if (PROFILE_KEY.matches(k)) put(profile, k, v) }
        json.put("profile", profile)
        val garages = JSONObject()
        Cars.ids(context).forEach { id ->
            val name = Garage.prefsName(id)
            val values = JSONObject()
            context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) -> put(values, k, v) }
            garages.put(name, values)
        }
        json.put("garages", garages)
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(JSON))
            zip.write(json.toString().toByteArray())
            zip.closeEntry()
            DIRS.forEach { dir ->
                val root = File(context.filesDir, dir)
                root.walkTopDown().filter { it.isFile }.forEach { f ->
                    zip.putNextEntry(ZipEntry("files/$dir/" + f.relativeTo(root).invariantSeparatorsPath))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }

    /** Restores a backup; the number of cars in it. Nothing changes unless the whole file reads fine. */
    fun read(context: Context, input: InputStream): Result<Int> = runCatching {
        val staging = File(context.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            var json: JSONObject? = null
            var total = 0L
            var entries = 0
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    require(++entries <= MAX_ENTRIES) { "too many files" }
                    if (e.isDirectory) continue
                    when {
                        e.name == JSON -> {
                            val bytes = readLimited(zip, MAX_JSON)
                            total += bytes.size
                            json = JSONObject(String(bytes))
                        }
                        FILE_ENTRY.matches(e.name) -> {
                            val target = File(staging, e.name.removePrefix("files/"))
                            require(target.canonicalPath.startsWith(staging.canonicalPath + File.separator)) { "bad name" }
                            target.parentFile?.mkdirs()
                            target.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = zip.read(buf)
                                    if (n < 0) break
                                    total += n
                                    require(total <= MAX_TOTAL) { "too big" }
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        // Anything else isn't ours: skipped.
                    }
                }
            }
            val data = json ?: error("not a DriveDeck backup")
            require(data.optInt("format") in 1..FORMAT) { "backup from a newer DriveDeck" }
            val profile = data.getJSONObject("profile")
            val garages = data.getJSONObject("garages")
            val names = garages.keys().asSequence().toList()
            require(names.isNotEmpty() && names.all { GARAGE_PREFS.matches(it) }) { "bad backup" }

            // All read: now replace what is there.
            // clear(), not deleteSharedPreferences: Android keeps the old values in memory after a delete.
            Cars.ids(context).forEach { context.getSharedPreferences(Garage.prefsName(it), Context.MODE_PRIVATE).edit().clear().commit() }
            val defaults = PreferenceManager.getDefaultSharedPreferences(context)
            defaults.edit().apply {
                defaults.all.keys.filter { PROFILE_KEY.matches(it) }.forEach { remove(it) }
                profile.keys().forEach { k -> if (PROFILE_KEY.matches(k)) set(this, k, profile.getJSONObject(k)) }
                putBoolean("car_asked", true)
            }.commit()
            names.forEach { name ->
                val values = garages.getJSONObject(name)
                context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().apply {
                    clear()
                    values.keys().forEach { k -> set(this, k, values.getJSONObject(k)) }
                }.commit()
            }
            DIRS.forEach { dir ->
                val target = File(context.filesDir, dir)
                target.deleteRecursively()
                File(staging, dir).takeIf { it.exists() }?.copyRecursively(target, overwrite = true)
            }
            Cars.ids(context).size
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun readLimited(input: InputStream, max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            require(out.size() <= max) { "too big" }
        }
        return out.toByteArray()
    }

    // --- preferences as JSON, with their type ---

    private fun put(into: JSONObject, key: String, value: Any?) {
        val o = when (value) {
            is String -> JSONObject().put("t", "s").put("v", value)
            is Int -> JSONObject().put("t", "i").put("v", value)
            is Long -> JSONObject().put("t", "l").put("v", value)
            is Boolean -> JSONObject().put("t", "b").put("v", value)
            is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
            is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(value.map { it.toString() }))
            else -> return
        }
        into.put(key, o)
    }

    private fun set(e: android.content.SharedPreferences.Editor, key: String, o: JSONObject) {
        when (o.optString("t")) {
            "s" -> e.putString(key, o.getString("v"))
            "i" -> e.putInt(key, o.getInt("v"))
            "l" -> e.putLong(key, o.getLong("v"))
            "b" -> e.putBoolean(key, o.getBoolean("v"))
            "f" -> e.putFloat(key, o.getDouble("v").toFloat())
            "ss" -> o.getJSONArray("v").let { a -> e.putStringSet(key, (0 until a.length()).map { a.getString(it) }.toSet()) }
        }
    }
}
