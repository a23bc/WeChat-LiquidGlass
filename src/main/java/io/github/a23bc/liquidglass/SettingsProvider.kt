package io.github.a23bc.liquidglass

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Read/write bridge between the standalone control surface (our own process)
 * and the hook path (the host app's process). Exported and read-only for
 * hooks: the hook queries a value on resume; the UI writes through update().
 * Values live in our own SharedPreferences store, so a hook query and a UI
 * write always agree.
 */
class SettingsProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "io.github.a23bc.liquidglass.config"
        val DIFFUSION_URI: Uri = Uri.parse("content://$AUTHORITY/diffusion")
        private const val STORE = "lg_ui_cfg"
        private const val KEY_DIFFUSION = "glassDiffusion"
        private const val DEFAULT_DIFFUSION = 0.5f
    }

    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, "diffusion", 1)
    }

    private fun prefs() = requireNotNull(context).getSharedPreferences(STORE, Context.MODE_PRIVATE)

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (matcher.match(uri) != 1) return null
        val cursor = MatrixCursor(arrayOf("value"))
        cursor.addRow(arrayOf<Any>(prefs().getFloat(KEY_DIFFUSION, DEFAULT_DIFFUSION)))
        return cursor
    }

    override fun onCreate(): Boolean = true

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        if (matcher.match(uri) != 1 || values == null) return 0
        val raw = values.get(KEY_DIFFUSION)
        val v = (raw as? Number)?.toFloat() ?: (raw as? String)?.toFloatOrNull() ?: return 0
        prefs().edit().putFloat(KEY_DIFFUSION, v).commit()
        context?.contentResolver?.notifyChange(DIFFUSION_URI, null)
        return 1
    }

    override fun getType(uri: Uri): String? =
        if (matcher.match(uri) == 1) "vnd.android.cursor.item/vnd.$AUTHORITY.diffusion" else null
}
