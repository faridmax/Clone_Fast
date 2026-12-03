package fr.clonefast.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var smsRoleHeld by mutableStateOf(false)

    // Le choix survit à une recréation de l'activité pendant un écran d'autorisation.
    private var role: Role? = null
    private var selected: Set<Category> = Category.entries.toSet()
    private var step = 0

    private val permissions = registerForActivityResult(RequestMultiplePermissions()) { prepare() }
    private val screen = registerForActivityResult(StartActivityForResult()) { prepare() }
    private val installScreen = registerForActivityResult(StartActivityForResult()) {
        if (Permissions.installIntent(this) == null) AppInstaller.installAll(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let { b ->
            role = b.getString("role")?.let { Role.valueOf(it) }
            b.getStringArray("selected")?.let { names -> selected = names.mapTo(HashSet()) { Category.valueOf(it) } }
            step = b.getInt("step")
        }
        enableEdgeToEdge()
        lifecycleScope.launch {
            Transfer.state.map { it.phase }.distinctUntilChanged().collect { phase ->
                val busy = phase !in setOf(Phase.IDLE, Phase.DONE, Phase.ERROR)
                if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (phase == Phase.DONE || phase == Phase.ERROR) AppInstaller.refresh(applicationContext)
            }
        }
        setContent {
            AppUi(
                smsRoleHeld = smsRoleHeld,
                onStart = { r, categories ->
                    role = r
                    selected = categories
                    step = 0
                    prepare()
                },
                onRestoreSms = { open(SmsRole.restoreIntent(this)) },
                onInstall = {
                    val ask = Permissions.installIntent(this)
                    if (ask != null) installScreen.launch(ask) else AppInstaller.installAll(this)
                },
                onPlayStore = { open(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$it"))) },
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("role", role?.name)
        outState.putStringArray("selected", selected.map { it.name }.toTypedArray())
        outState.putInt("step", step)
    }

    override fun onResume() {
        super.onResume()
        smsRoleHeld = SmsRole.isDefault(this)
        if (Transfer.state.value.phase == Phase.IDLE) AppInstaller.refresh(applicationContext)
    }

    /**
     * Enchaîne les autorisations, chacune demandée une seule fois. Un refus n'arrête rien :
     * la catégorie concernée est simplement signalée comme non copiée dans le bilan.
     */
    private fun prepare() {
        val r = role ?: return
        while (true) {
            when (step++) {
                0 -> Permissions.missing(this, r, selected).takeIf { it.isNotEmpty() }?.let {
                    permissions.launch(it)
                    return
                }
                1 -> if (Category.FILES in selected) Permissions.storageIntent(this)?.let {
                    Toast.makeText(this, "Activez l'accès aux fichiers, puis revenez en arrière", Toast.LENGTH_LONG).show()
                    if (runCatching { screen.launch(it) }.isSuccess) return
                }
                2 -> if (r == Role.RECEIVER) SmsRole.requestIntent(this)?.let {
                    if (runCatching { screen.launch(it) }.isSuccess) return
                }
                else -> {
                    role = null
                    if (r == Role.SENDER) Transfer.startSender(this, selected) else Transfer.startReceiver(this)
                    return
                }
            }
        }
    }

    private fun open(i: Intent) {
        runCatching { startActivity(i) }
            .onFailure { Toast.makeText(this, "Écran indisponible sur ce téléphone", Toast.LENGTH_LONG).show() }
    }
}
