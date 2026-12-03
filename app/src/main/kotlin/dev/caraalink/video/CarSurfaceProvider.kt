package dev.caraalink.video

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.view.Surface
import dev.caraalink.shell.CarShell

/**
 * Car apps mode: hands the car helper the surface our car screen shows the
 * phone apps in, so it can draw its apps display there. Only for the helper:
 * it must give the token DriveDeck started it with.
 */
class CarSurfaceProvider : ContentProvider() {

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        if (arg == null || arg != CarShell.token(context)) return null
        val surface = when (method) {
            "surface" -> appsSurface
            "split" -> splitSurface
            else -> null
        }?.takeIf { it.isValid } ?: return null
        return Bundle().apply { putParcelable("surface", surface) }
    }

    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        /** The apps area's surface on the car screen, while it's showing. */
        @Volatile var appsSurface: Surface? = null
        /** Split screen: the second apps pane's surface, while it's showing. */
        @Volatile var splitSurface: Surface? = null
    }
}
