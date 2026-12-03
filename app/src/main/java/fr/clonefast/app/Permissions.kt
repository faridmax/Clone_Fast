package fr.clonefast.app

import android.Manifest.permission as P
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

object Permissions {
    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun hasStorage(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else granted(ctx, P.WRITE_EXTERNAL_STORAGE)

    @SuppressLint("InlinedApi")
    fun missing(ctx: Context, role: Role, categories: Set<Category>): Array<String> {
        val write = role == Role.RECEIVER
        val wanted = buildList {
            if (Category.CONTACTS in categories) {
                add(P.READ_CONTACTS)
                if (write) add(P.WRITE_CONTACTS)
            }
            if (Category.CALLS in categories) {
                add(P.READ_CALL_LOG)
                if (write) add(P.WRITE_CALL_LOG)
            }
            if (Category.CALENDAR in categories) {
                add(P.READ_CALENDAR)
                if (write) add(P.WRITE_CALENDAR)
            }
            if (Category.SMS in categories || Category.MMS in categories) {
                add(P.READ_SMS)
                if (write) add(P.RECEIVE_SMS)
            }
            if (Category.FILES in categories && Build.VERSION.SDK_INT < 30) {
                add(P.READ_EXTERNAL_STORAGE)
                add(P.WRITE_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= 33) add(P.POST_NOTIFICATIONS)
        }
        return wanted.filterNot { granted(ctx, it) }.toTypedArray()
    }

    /** Écran « Accès à tous les fichiers » (Android 11 et plus), ou null si déjà accordé. */
    fun storageIntent(ctx: Context): Intent? {
        if (Build.VERSION.SDK_INT < 30 || hasStorage(ctx)) return null
        val direct = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
        return if (direct.resolveActivity(ctx.packageManager) != null) direct
        else Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
    }

    fun installIntent(ctx: Context): Intent? =
        if (Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()) null
        else Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
}
