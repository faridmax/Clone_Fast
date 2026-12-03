package fr.clonefast.app

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

enum class Role { SENDER, RECEIVER }
enum class Phase { IDLE, SEARCHING, CONNECTING, CONFIRM, RUNNING, DONE, ERROR }
enum class Status { WAITING, RUNNING, FINISHED }

data class Peer(val name: String, val host: String, val port: Int)
data class Line(val status: Status = Status.WAITING, val done: Long = 0, val total: Long = 0, val tally: Tally? = null)
data class State(
    val phase: Phase = Phase.IDLE,
    val role: Role = Role.SENDER,
    val peers: List<Peer> = emptyList(),
    val addresses: List<String> = emptyList(),
    val code: String = "",
    val confirmed: Boolean = false,
    val peerName: String = "",
    val lines: Map<Category, Line> = emptyMap(),
    val error: String = "",
)

/** Le moteur du transfert. Unique dans le processus : l'écran et le service ne font que l'observer. */
@SuppressLint("StaticFieldLeak") // uniquement le contexte de l'application
object Transfer {
    const val PORT = 47821
    private const val END = 255
    private const val MAX_RECORD = 48_000_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private var job: Job? = null
    private var categories: Set<Category> = emptySet()
    private var discovery: Closeable? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var socket: Socket? = null
    private var confirmation = CompletableDeferred<Unit>()

    /** La liaison est perdue : à ne pas confondre avec une erreur de lecture d'un contact ou d'un SMS. */
    private class LinkException(cause: Throwable) : RuntimeException(cause)

    fun startReceiver(ctx: Context) {
        val app = ctx.applicationContext
        reset()
        _state.value = State(Phase.SEARCHING, Role.RECEIVER, addresses = localAddresses())
        TransferService.start(app)
        launch {
            val srv = ServerSocket()
            server = srv
            srv.reuseAddress = true
            try { srv.bind(InetSocketAddress(PORT)) } catch (_: IOException) { srv.bind(InetSocketAddress(0)) }
            discovery = Discovery.advertise(app, deviceName(app), srv.localPort)
            if (srv.localPort != PORT) _state.update { s -> s.copy(addresses = s.addresses.map { "$it:${srv.localPort}" }) }
            while (true) {
                val s = srv.accept()
                socket = s
                // Un appareil quelconque du réseau qui se connecte ne doit pas faire échouer l'attente.
                val ch = try { open(s, false) } catch (_: Exception) { s.close(); continue }
                srv.close()
                closeDiscovery()
                session(app, s, ch, false)
                return@launch
            }
        }
    }

    fun startSender(ctx: Context, selected: Set<Category>) {
        val app = ctx.applicationContext
        reset()
        categories = selected
        _state.value = State(Phase.SEARCHING, Role.SENDER)
        TransferService.start(app)
        discovery = Discovery.search(app) { peer ->
            _state.update { s ->
                if (s.phase != Phase.SEARCHING) s
                else s.copy(peers = s.peers.filter { it.name != peer.name } + peer)
            }
            // Un seul téléphone en vue : inutile de demander à l'utilisateur de le choisir.
            scope.launch {
                delay(3000)
                val s = _state.value
                if (s.phase == Phase.SEARCHING && s.role == Role.SENDER && s.peers.size == 1 && s.peers[0] == peer) {
                    connect(app, peer.host, peer.port)
                }
            }
        }
    }

    @Synchronized
    fun connect(ctx: Context, host: String, port: Int) {
        val app = ctx.applicationContext
        if (_state.value.phase != Phase.SEARCHING) return
        _state.update { it.copy(phase = Phase.CONNECTING) }
        closeDiscovery()
        launch {
            val s = Socket()
            socket = s
            val address = InetAddress.getByName(host)
            useWifi(app, s, address)
            s.connect(InetSocketAddress(address, port), 10_000)
            session(app, s, open(s, true), true)
        }
    }

    /** Sans cela, un Wi-Fi sans Internet (partage de connexion) serait ignoré au profit de la 4G. */
    private fun useWifi(ctx: Context, s: Socket, address: InetAddress) {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        val network = cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                cm.getLinkProperties(n)?.routes.orEmpty().any { !it.isDefaultRoute && it.matches(address) }
        }
        if (network != null) runCatching { network.bindSocket(s) }
    }

    fun confirm() {
        _state.update { it.copy(confirmed = true) }
        confirmation.complete(Unit)
    }

    /** Arrête tout et revient à l'accueil. */
    @Synchronized
    fun reset() {
        job?.cancel()
        job = null
        closeDiscovery()
        runCatching { server?.close() }
        runCatching { socket?.close() }
        server = null
        socket = null
        confirmation = CompletableDeferred()
        _state.value = State()
    }

    private fun closeDiscovery() {
        runCatching { discovery?.close() }
        discovery = null
    }

    private fun launch(block: suspend CoroutineScope.() -> Unit) {
        job = scope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (!isActive) return@launch // annulé par l'utilisateur
                android.util.Log.w("Transfert", "Échec", e)
                closeDiscovery()
                val msg = when (_state.value.phase) {
                    Phase.CONNECTING -> "Connexion impossible. Les deux téléphones sont-ils sur le même Wi-Fi ?"
                    Phase.CONFIRM -> "L'autre téléphone a annulé ou s'est déconnecté."
                    Phase.RUNNING -> "La liaison a été coupée. Relancez le transfert : il reprendra sans refaire ce qui est déjà copié."
                    else -> "Le réseau Wi-Fi n'est pas disponible."
                }
                _state.update { it.copy(phase = Phase.ERROR, error = msg) }
            } finally {
                if (isActive) {
                    runCatching { socket?.close() }
                    runCatching { server?.close() }
                }
            }
        }
    }

    private fun open(s: Socket, isSender: Boolean): SecureChannel {
        s.soTimeout = 10_000
        s.tcpNoDelay = true
        s.keepAlive = true
        return SecureChannel.handshake(s, isSender)
    }

    private suspend fun session(ctx: Context, s: Socket, ch: SecureChannel, isSender: Boolean) {
        s.soTimeout = 10 * 60_000 // l'import d'un gros lot de SMS peut faire patienter l'émetteur
        _state.update { it.copy(phase = Phase.CONFIRM, code = ch.code) }
        confirmation.await()
        // Rien de personnel ne circule tant que les deux côtés n'ont pas validé le code.
        ch.output.writeByte(1)
        ch.output.flush()
        if (ch.input.readByte().toInt() != 1) throw IOException("Refusé")

        val hello = JSONObject().put("name", deviceName(ctx))
        if (isSender) hello.put("categories", JSONArray(categories.map { it.name }))
        writeJson(ch.output, hello)
        ch.output.flush()
        val peer = readJson(ch.input) ?: throw IOException("Flux corrompu")
        val list = if (isSender) Category.entries.filter { it in categories } else {
            val names = peer.getJSONArray("categories").let { a -> (0 until a.length()).map(a::getString) }
            Category.entries.filter { it.name in names }
        }
        _state.update {
            it.copy(phase = Phase.RUNNING, peerName = peer.getString("name"), lines = list.associateWith { Line() })
        }

        if (isSender) {
            for (c in list) {
                ch.output.writeByte(c.ordinal)
                send(ctx, c, ch)
                finishLine(c, Tally.of(readJson(ch.input) ?: throw IOException("Flux corrompu")))
            }
            ch.output.writeByte(END)
            ch.output.flush()
            ch.input.readByte()
        } else {
            while (true) {
                val id = ch.input.readUnsignedByte()
                if (id == END) break
                val c = Category.entries.getOrNull(id) ?: throw IOException("Flux corrompu")
                val tally = receive(ctx, c, ch)
                writeJson(ch.output, tally.toJson())
                ch.output.flush()
                finishLine(c, tally)
            }
            ch.output.writeByte(1)
            ch.output.flush()
        }
        _state.update { it.copy(phase = Phase.DONE) }
    }

    private fun send(ctx: Context, c: Category, ch: SecureChannel) {
        val progress = progressFor(c)
        progress(0, 0)
        val source = sourceFor(c)
        if (source == null) {
            var error = ""
            val entries = try {
                if (c == Category.FILES) listUserFiles(ctx) else listUserApps(ctx)
            } catch (e: Exception) {
                error = explain(e)
                emptyList()
            }
            ch.output.writeUTF(error)
            sendFiles(entries, ch.input, ch.output, progress)
            return
        }
        var error = ""
        val total = runCatching { source.count(ctx) }.getOrDefault(0).toLong()
        ch.output.writeInt(total.toInt())
        try {
            var n = 0L
            source.export(ctx) { record ->
                link { writeJson(ch.output, record) }
                progress(++n, maxOf(n, total))
            }
        } catch (e: LinkException) {
            throw e
        } catch (e: Exception) {
            error = explain(e)
        }
        ch.output.writeInt(-1)
        ch.output.writeUTF(error)
        ch.output.flush()
    }

    private fun receive(ctx: Context, c: Category, ch: SecureChannel): Tally {
        val tally = Tally()
        val progress = progressFor(c)
        progress(0, 0)
        val source = sourceFor(c)
        if (source == null) {
            val remote = ch.input.readUTF()
            if (c == Category.FILES) receiveUserFiles(ctx, ch.input, ch.output, tally, progress)
            else receiveApps(ctx, ch.input, ch.output, tally, progress)
            if (remote.isNotEmpty()) tally.error = "Ancien téléphone : $remote"
            return tally
        }
        val total = ch.input.readInt().toLong()
        val importer = try { source.importer(ctx, tally) } catch (e: Exception) {
            tally.error = explain(e)
            null
        }
        var n = 0L
        while (true) {
            val record = readJson(ch.input) ?: break
            if (importer != null) {
                try { importer.add(record) } catch (e: Exception) {
                    android.util.Log.w("Transfert", "Import ${c.name}", e)
                    tally.failed++
                }
            }
            progress(++n, maxOf(n, total))
        }
        val remote = ch.input.readUTF()
        try { importer?.finish() } catch (e: Exception) { tally.error = explain(e) }
        if (remote.isNotEmpty()) tally.error = "Ancien téléphone : $remote"
        return tally
    }

    private inline fun link(block: () -> Unit) = try { block() } catch (e: IOException) { throw LinkException(e) }

    private fun explain(e: Exception) =
        if (e is SecurityException) "Autorisation refusée" else e.message ?: e.javaClass.simpleName

    private fun writeJson(out: DataOutputStream, j: JSONObject) {
        val b = j.toString().toByteArray()
        out.writeInt(b.size)
        out.write(b)
    }

    private fun readJson(input: DataInputStream): JSONObject? {
        val n = input.readInt()
        if (n == -1) return null
        if (n < 0 || n > MAX_RECORD) throw IOException("Flux corrompu")
        return JSONObject(String(ByteArray(n).also { input.readFully(it) }))
    }

    private fun progressFor(c: Category): (Long, Long) -> Unit {
        var last = 0L
        return { done, total ->
            val now = SystemClock.elapsedRealtime()
            if (now - last > 150 || done == 0L) {
                last = now
                setLine(c, Line(Status.RUNNING, done, total))
            }
        }
    }

    private fun finishLine(c: Category, t: Tally) = setLine(c, Line(Status.FINISHED, tally = t))
    private fun setLine(c: Category, l: Line) = _state.update { it.copy(lines = it.lines + (c to l)) }

    private fun deviceName(ctx: Context): String =
        (if (Build.VERSION.SDK_INT >= 25) Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME) else null)
            ?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER} ${Build.MODEL}"

    private fun localAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("ccmni") }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())
}
