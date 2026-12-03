package fr.clonefast.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val Light = lightColorScheme(
    primary = Color(0xFF0B5D57), onPrimary = Color.White,
    primaryContainer = Color(0xFFCFE9E5), onPrimaryContainer = Color(0xFF00201D),
    secondaryContainer = Color(0xFFFFE3A8), onSecondaryContainer = Color(0xFF2B1D00),
    background = Color(0xFFF6F8F7), surface = Color(0xFFF6F8F7), error = Color(0xFFB3261E),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7FD3CA), onPrimary = Color(0xFF003733),
    primaryContainer = Color(0xFF0B4A45), onPrimaryContainer = Color(0xFFCFE9E5),
    secondaryContainer = Color(0xFF5C4200), onSecondaryContainer = Color(0xFFFFE3A8),
    background = Color(0xFF101413), surface = Color(0xFF101413),
)

@Composable
fun AppUi(
    smsRoleHeld: Boolean,
    onStart: (Role, Set<Category>) -> Unit,
    onRestoreSms: () -> Unit,
    onInstall: () -> Unit,
    onPlayStore: (String) -> Unit,
) {
    val state by Transfer.state.collectAsStateWithLifecycle()
    val install by AppInstaller.state.collectAsStateWithLifecycle()
    val idle = state.phase in setOf(Phase.IDLE, Phase.DONE, Phase.ERROR)

    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (smsRoleHeld && idle) RestoreSms(onRestoreSms)
                    when (state.phase) {
                        Phase.IDLE -> Home(onStart)
                        Phase.SEARCHING, Phase.CONNECTING -> if (state.role == Role.RECEIVER) Waiting(state) else Searching(state)
                        Phase.CONFIRM -> Confirm(state)
                        Phase.RUNNING -> Running(state)
                        Phase.DONE -> Done(state)
                        Phase.ERROR -> Failure(state)
                    }
                    if (idle && install.apps.isNotEmpty()) Apps(install, onInstall, onPlayStore)
                }
            }
        }
        BackHandler(enabled = state.phase != Phase.IDLE && state.phase != Phase.RUNNING) { Transfer.reset() }
    }
}

@Composable
private fun Title(text: String, sub: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (sub != null) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Home(onStart: (Role, Set<Category>) -> Unit) {
    var off by rememberSaveable { mutableStateOf(listOf<String>()) }
    var details by rememberSaveable { mutableStateOf(false) }
    val selected = Category.entries.filter { it.name !in off }.toSet()

    Title("Quel est ce téléphone ?", "Ouvrez l'application sur les deux téléphones, connectés au même Wi-Fi.")
    RoleCard("Ancien téléphone", "Envoyer toutes mes données", R.drawable.ic_send, selected.isNotEmpty()) {
        onStart(Role.SENDER, selected)
    }
    RoleCard("Nouveau téléphone", "Recevoir les données", R.drawable.ic_receive, true) {
        onStart(Role.RECEIVER, Category.entries.toSet())
    }
    TextButton(onClick = { details = !details }) {
        Text(if (details) "Masquer le choix des données" else "Choisir les données à envoyer (${selected.size} sur ${Category.entries.size})")
    }
    if (details) Card {
        Column(Modifier.padding(vertical = 8.dp)) {
            for (c in Category.entries) Row(
                Modifier.fillMaxWidth()
                    .toggleable(c in selected, role = SemanticsRole.Checkbox) { on -> off = if (on) off - c.name else off + c.name }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Checkbox(c in selected, onCheckedChange = null)
                Column {
                    Text(c.label, fontWeight = FontWeight.Medium)
                    Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    Text(
        "Non copiables, car Android les protège : mots de passe, comptes, et données internes des applications (banque, jeux…).",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun RoleCard(title: String, sub: String, icon: Int, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick, Modifier.fillMaxWidth().heightIn(min = 104.dp), enabled = enabled,
        shape = MaterialTheme.shapes.large,
    ) {
        Icon(painterResource(icon), null, Modifier.size(32.dp))
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(sub)
        }
    }
}

@Composable
private fun Busy(text: String) = Row(
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    CircularProgressIndicator(Modifier.size(28.dp))
    Text(text)
}

@Composable
private fun Cancel(text: String = "Annuler") =
    OutlinedButton({ Transfer.reset() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(text) }

@Composable
private fun Waiting(s: State) {
    Title("Prêt à recevoir", "Sur l'ancien téléphone, appuyez sur « Ancien téléphone ».")
    Busy("En attente de l'ancien téléphone…")
    if (s.addresses.isEmpty()) {
        Text("Ce téléphone n'est connecté à aucun Wi-Fi.", color = MaterialTheme.colorScheme.error)
    } else {
        Text(
            "S'il ne trouve pas ce téléphone, saisissez-y cette adresse : ${s.addresses.joinToString(" ou ")}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Cancel()
}

@Composable
private fun Searching(s: State) {
    val ctx = LocalContext.current
    var manual by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }

    Title("Recherche du nouveau téléphone", "Appuyez-y sur « Nouveau téléphone ».")
    if (s.phase == Phase.CONNECTING) Busy("Connexion…") else {
        Busy(if (s.peers.size == 1) "${s.peers[0].name} trouvé, connexion…" else "Recherche sur le Wi-Fi…")
        for (p in s.peers) Card(Modifier.fillMaxWidth().clickable { Transfer.connect(ctx, p.host, p.port) }) {
            Text(p.name, Modifier.padding(20.dp), fontWeight = FontWeight.Medium)
        }
        if (manual) {
            OutlinedTextField(
                address, { address = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Adresse affichée sur le nouveau téléphone") }, placeholder = { Text("192.168.1.20") },
            )
            Button(
                {
                    val parts = address.trim().split(":")
                    Transfer.connect(ctx, parts[0], parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: Transfer.PORT)
                },
                Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = address.isNotBlank(),
            ) { Text("Se connecter") }
        } else {
            TextButton({ manual = true }) { Text("Téléphone introuvable ? Saisir son adresse") }
        }
        Text(
            "Sans box Wi-Fi : activez le partage de connexion sur un téléphone et connectez-y l'autre.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Cancel()
}

@Composable
private fun Confirm(s: State) {
    Title("Même code sur les deux téléphones ?", "Ce code garantit que vos données vont au bon appareil.")
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.primaryContainer)) {
        Text(
            s.code.chunked(3).joinToString(" "), Modifier.padding(28.dp).align(Alignment.CenterHorizontally),
            fontSize = 44.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
        )
    }
    if (s.confirmed) {
        Busy("Validez aussi sur l'autre téléphone…")
    } else {
        Button({ Transfer.confirm() }, Modifier.fillMaxWidth().heightIn(min = 60.dp)) { Text("Oui, transférer", fontSize = 18.sp) }
    }
    Cancel(if (s.confirmed) "Annuler" else "Non, annuler")
}

@Composable
private fun Running(s: State) {
    var ask by remember { mutableStateOf(false) }
    Title(
        "Transfert en cours",
        (if (s.role == Role.SENDER) "Vers ${s.peerName}" else "Depuis ${s.peerName}") +
            ". Gardez les téléphones proches et branchés.",
    )
    Lines(s)
    if (ask) {
        Text("Ce qui est déjà copié sera conservé.")
        Cancel("Oui, arrêter le transfert")
        TextButton({ ask = false }) { Text("Continuer") }
    } else {
        TextButton({ ask = true }) { Text("Arrêter") }
    }
}

@Composable
private fun Lines(s: State) {
    for ((c, l) in s.lines) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val t = l.tally
        val bytes = c == Category.FILES || c == Category.APPS
        Text(c.label, fontWeight = FontWeight.Medium)
        if (l.status == Status.RUNNING) {
            if (l.total > 0) LinearProgressIndicator({ (l.done.toFloat() / l.total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Text(
            when {
                t != null -> summary(t)
                l.status == Status.WAITING -> "En attente"
                l.total == 0L -> "Préparation…"
                bytes -> "${formatSize(l.done)} sur ${formatSize(l.total)}"
                else -> "${l.done} sur ${l.total}"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (t != null && (t.error != null || t.failed > 0)) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun s(n: Int) = if (n > 1) "s" else ""

private fun summary(t: Tally): String = buildList {
    if (t.ok > 0) add("${t.ok} copié${s(t.ok)}")
    if (t.already > 0) add("${t.already} déjà présent${s(t.already)}")
    if (t.failed > 0) add("${t.failed} en échec")
    t.error?.let { add(it) }
}.joinToString(" · ").ifEmpty { "Rien à copier" }

@Composable
private fun Done(s: State) {
    val problems = s.lines.values.any { it.tally?.let { t -> t.error != null || t.failed > 0 } == true }
    Title(
        if (problems) "Terminé, avec des éléments manquants" else "Transfert terminé",
        if (s.role == Role.SENDER) "Gardez l'ancien téléphone jusqu'à avoir vérifié le nouveau." else null,
    )
    Lines(s)
    if (s.role == Role.RECEIVER) Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("WhatsApp", fontWeight = FontWeight.Medium)
            Text(
                "Pour récupérer les discussions, utilisez WhatsApp sur l'ancien téléphone : Paramètres, Discussions, " +
                    "Transférer les discussions. Faites-le avant d'effacer l'ancien téléphone.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    Button({ Transfer.reset() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Retour à l'accueil") }
}

@Composable
private fun Failure(s: State) {
    Title("Transfert interrompu", s.error)
    if (s.lines.isNotEmpty()) Lines(s)
    Button({ Transfer.reset() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Recommencer") }
}

@Composable
private fun RestoreSms(onRestore: () -> Unit) {
    Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Remettez votre application SMS", fontWeight = FontWeight.Bold)
            Text("Clone Fast reçoit encore vos SMS. Choisissez à nouveau votre application habituelle, sinon vous ne pourrez ni envoyer de messages, ni recevoir de MMS.")
            Button(onRestore) { Text("Choisir l'application SMS") }
        }
    }
}

@Composable
private fun Apps(s: InstallState, onInstall: () -> Unit, onPlayStore: (String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Applications reçues : ${s.apps.size}", fontWeight = FontWeight.Bold)
            Text("Android demande une confirmation pour chacune.", style = MaterialTheme.typography.bodyMedium)
            Button(onInstall, Modifier.fillMaxWidth(), enabled = s.current == null) {
                Text(if (s.current == null) "Tout installer" else "Installation…")
            }
            for (a in s.apps) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text(a.label)
                    if (a.problem != null) {
                        Text(a.problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (a.problem != null) TextButton({ onPlayStore(a.pkg) }) { Text("Play Store") }
            }
        }
    }
}
