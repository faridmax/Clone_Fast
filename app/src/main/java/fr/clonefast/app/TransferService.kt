package fr.clonefast.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Empêche Android de couper le transfert quand l'écran s'éteint ou que l'application est en arrière-plan. */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this, 1, notification("En attente de l'autre téléphone"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (wake == null) {
            acquireLocks()
            scope.launch {
                Transfer.state.map { it.phase }.distinctUntilChanged().collect { phase ->
                    when (phase) {
                        Phase.RUNNING -> (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                            .notify(1, notification("Transfert en cours"))
                        Phase.IDLE, Phase.DONE, Phase.ERROR -> stopSelf()
                        else -> {}
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun acquireLocks() {
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "transfert:cpu").apply { acquire(6 * 3600_000L) }
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifi = (applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager)
            ?.createWifiLock(mode, "transfert:wifi")?.apply { acquire() }
    }

    /** Android 15 limite ce type de service à 6 h ; la reprise évite alors de tout recommencer. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        wake?.let { if (it.isHeld) it.release() }
        wifi?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(text: String) = run {
        if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL, "Transfert", NotificationManager.IMPORTANCE_LOW),
            )
        }
        NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_send)
            .setContentTitle(getString(R.string.app_name)).setContentText(text).setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            ).build()
    }

    companion object {
        private const val CHANNEL = "transfert"
        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, TransferService::class.java)) }
        }
    }
}
