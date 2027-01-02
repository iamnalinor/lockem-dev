package dev.nalinor.lockem.gallery

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.database.Cursor
import android.net.Uri
import dev.nalinor.lockem.R

/**
 * Adds the gallery to the menu of the launcher icon when a dev build starts. A content provider is
 * the only part of an app that Android starts without any call from the shared code.
 */
class GalleryShortcut : ContentProvider() {
    override fun onCreate(): Boolean {
        val context = context ?: return false
        val open = Intent(context, GalleryActivity::class.java).setAction(Intent.ACTION_VIEW)
        val shortcut =
            ShortcutInfo
                .Builder(context, "gallery")
                .setShortLabel(context.getString(R.string.gallery))
                .setIntent(open)
                .build()
        try {
            context.getSystemService(ShortcutManager::class.java)?.pushDynamicShortcut(shortcut)
        } catch (_: IllegalStateException) {
            // The phone is locked after a restart. The next start of the app adds the shortcut.
        }
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int = 0
}
