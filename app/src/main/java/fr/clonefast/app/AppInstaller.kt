package fr.clonefast.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class ReceivedApp(val pkg: String, val label: String, val problem: String? = null)
data class InstallState(val apps: List<ReceivedApp> = emptyList(), val current: String? = null)

/** Installe à la suite les applications reçues. Android impose une confirmation pour chacune. */
object AppInstaller {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(InstallState())
    val state: StateFlow<InstallState> = _state

    fun dir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "applications").apply { mkdirs() }

    /** Relit le dossier : la liste survit à une fermeture de l'application. */
    fun refresh(ctx: Context) = scope.launch {
        val pm = ctx.packageManager
        val installed = pm.getInstalledApplications(0).mapTo(HashSet()) { it.packageName }
        val apps = dir(ctx).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { d ->
            if (d.name in installed) {
                d.deleteRecursively()
                return@mapNotNull null
            }
            val base = File(d, "base.apk").takeIf { it.exists() } ?: d.listFiles()?.firstOrNull { it.extension == "apk" }
                ?: return@mapNotNull null
            val info = runCatching { pm.getPackageArchiveInfo(base.path, 0)?.applicationInfo }.getOrNull()
            info?.sourceDir = base.path
            info?.publicSourceDir = base.path
            val label = runCatching { info?.loadLabel(pm)?.toString() }.getOrNull() ?: d.name
            ReceivedApp(d.name, label, _state.value.apps.find { it.pkg == d.name }?.problem)
        }.sortedBy { it.label.lowercase() }
        _state.update { it.copy(apps = apps) }
    }

    fun installAll(ctx: Context) {
        _state.update { s -> s.copy(apps = s.apps.map { it.copy(problem = null) }) }
        next(ctx.applicationContext)
    }

    private fun next(ctx: Context) {
        val app = _state.value.apps.firstOrNull { it.problem == null }
        _state.update { it.copy(current = app?.pkg) }
        if (app == null) return
        scope.launch {
            try { commit(ctx, app.pkg) } catch (e: Exception) { finished(ctx, app.pkg, e.message ?: "Échec") }
        }
    }

    private fun commit(ctx: Context, pkg: String) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            for (apk in File(dir(ctx), pkg).listFiles().orEmpty().filter { it.extension == "apk" }) {
                session.openWrite(apk.name, 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val callback = PendingIntent.getBroadcast(
                ctx, id, Intent(ctx, InstallReceiver::class.java).putExtra("app", pkg), flags,
            )
            session.commit(callback.intentSender)
        }
    }

    fun finished(ctx: Context, pkg: String, problem: String?) {
        if (problem == null) File(dir(ctx), pkg).deleteRecursively()
        _state.update { s ->
            s.copy(apps = if (problem == null) s.apps.filter { it.pkg != pkg }
            else s.apps.map { if (it.pkg == pkg) it.copy(problem = problem) else it })
        }
        next(ctx.applicationContext)
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pkg = intent.getStringExtra("app") ?: return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS -> AppInstaller.finished(ctx, pkg, null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppInstaller.finished(ctx, pkg, "Non installée")
            PackageInstaller.STATUS_FAILURE_STORAGE -> AppInstaller.finished(ctx, pkg, "Place insuffisante")
            else -> AppInstaller.finished(ctx, pkg, "Incompatible avec ce téléphone")
        }
    }
}
