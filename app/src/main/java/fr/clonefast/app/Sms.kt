package fr.clonefast.app

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.provider.Telephony
import android.widget.Toast
import androidx.core.app.NotificationCompat

/** L'application n'est « application SMS par défaut » que le temps d'écrire les SMS copiés. */
object SmsRole {
    private const val PREFS = "sms"

    // getDefaultSmsPackage peut renvoyer null sur Android 10+ alors que le rôle est bien attribué.
    fun isDefault(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 29) ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_SMS)
        else Telephony.Sms.getDefaultSmsPackage(ctx) == ctx.packageName

    /** null si inutile (déjà obtenu) ou impossible (tablette sans téléphonie). */
    fun requestIntent(ctx: Context): Intent? {
        if (isDefault(ctx)) return null
        val current = Telephony.Sms.getDefaultSmsPackage(ctx)
        if (current != null) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("previous", current).apply()
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = ctx.getSystemService(RoleManager::class.java)
            return if (rm.isRoleAvailable(RoleManager.ROLE_SMS)) rm.createRequestRoleIntent(RoleManager.ROLE_SMS) else null
        }
        return Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
            .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, ctx.packageName)
    }

    /** Android interdit de rendre le rôle à une autre application soi-même : on ouvre le bon écran. */
    fun restoreIntent(ctx: Context): Intent {
        val previous = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("previous", null)
        return if (Build.VERSION.SDK_INT < 29 && previous != null) {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, previous)
        } else if (Build.VERSION.SDK_INT >= 24) {
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        } else {
            Intent(Settings.ACTION_SETTINGS)
        }
    }
}

/** Un SMS arrivé pendant le transfert doit être enregistré par nous, sinon il serait perdu. */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
        val first = parts.firstOrNull() ?: return
        val from = first.displayOriginatingAddress ?: return
        val body = parts.joinToString("") { it.displayMessageBody.orEmpty() }
        ctx.contentResolver.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put("address", from)
                put("body", body)
                put("date", System.currentTimeMillis())
                put("date_sent", first.timestampMillis)
                put("read", 0)
                put("seen", 0)
            },
        )
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("sms", "SMS reçus", NotificationManager.IMPORTANCE_HIGH))
        }
        nm.notify(
            from.hashCode(),
            NotificationCompat.Builder(ctx, "sms").setSmallIcon(R.drawable.ic_receive)
                .setContentTitle(from).setContentText(body).setAutoCancel(true).build(),
        )
    }
}

/** Exigé par Android. Le téléchargement des MMS n'est pas pris en charge pendant le transfert. */
class MmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {}
}

/** Exigé par Android. */
class RespondService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}

/** Exigé par Android. Renvoie vers l'application, qui propose de remettre l'application SMS habituelle. */
class SmsComposeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Toast.makeText(this, "Remettez d'abord votre application SMS habituelle", Toast.LENGTH_LONG).show()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
