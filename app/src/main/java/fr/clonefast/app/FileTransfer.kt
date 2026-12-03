package fr.clonefast.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.media.MediaScannerConnection
import android.os.Environment
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

class FileEntry(val path: String, val file: File) {
    val size = file.length()
    val modified = file.lastModified()
}

private const val CHUNK = 64 * 1024
private const val MARGIN = 300L * 1024 * 1024 // place laissée libre sur le nouveau téléphone
private val LOCKED = Regex("(Carte SD( [0-9]+)?/)?Android/(data|obb)")
private const val PART_SUFFIX = ".transfert-part"

// ---------------------------------------------------------------- Ancien téléphone

fun listUserFiles(ctx: Context): List<FileEntry> {
    if (!Permissions.hasStorage(ctx)) throw SecurityException()
    val out = ArrayList<FileEntry>()
    ctx.getExternalFilesDirs(null).filterNotNull().forEachIndexed { i, dir ->
        val root = File(dir.path.substringBefore("/Android/"))
        walk(root, if (i == 0) "" else if (i == 1) "Carte SD/" else "Carte SD $i/", out)
    }
    return out
}

private fun walk(dir: File, prefix: String, out: MutableList<FileEntry>) {
    for (f in dir.listFiles() ?: return) {
        val path = prefix + f.name
        if (f.isDirectory) {
            // Android/data et Android/obb sont verrouillés par Android ; Android/media (WhatsApp) ne l'est pas.
            if (!LOCKED.matches(path) && f.name != ".thumbnails" && f.name != "lost+found") walk(f, "$path/", out)
        } else if (f.isFile && !f.name.startsWith(".trashed-") && !f.name.endsWith(PART_SUFFIX)) {
            out += FileEntry(path, f)
        }
    }
}

fun listUserApps(ctx: Context): List<FileEntry> =
    ctx.packageManager.getInstalledApplications(0)
        .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != ctx.packageName }
        .flatMap { app ->
            (listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()).map { File(it) }.filter { it.canRead() }
                .map { FileEntry("${app.packageName}/${it.name}", it) }
        }

/** Envoie la liste, attend que le récepteur dise ce qui lui manque, puis n'envoie que cela. */
fun sendFiles(
    entries: List<FileEntry>, input: DataInputStream, out: DataOutputStream, progress: (Long, Long) -> Unit,
) {
    out.writeInt(entries.size)
    for (e in entries) {
        out.writeUTF(e.path)
        out.writeLong(e.size)
        out.writeLong(e.modified)
    }
    out.flush()
    val needed = ByteArray((entries.size + 7) / 8).also { input.readFully(it) }
    val todo = entries.filterIndexed { i, _ -> needed[i / 8].toInt() shr (i % 8) and 1 == 1 }
    val total = todo.sumOf { it.size }
    var done = 0L
    val buf = ByteArray(CHUNK)
    for (e in todo) {
        val source = try { e.file.inputStream() } catch (_: IOException) { null }
        var status = if (source == null) -1 else 0
        source?.use {
            while (true) {
                val n = try { it.read(buf) } catch (_: IOException) { status = -1; -1 }
                if (n < 0) break
                if (n == 0) continue
                out.writeInt(n)
                out.write(buf, 0, n)
                done += n
                progress(done, total)
            }
        }
        out.writeInt(status) // 0 = fichier complet, -1 = illisible
    }
    out.flush()
}

// ---------------------------------------------------------------- Nouveau téléphone

fun receiveUserFiles(ctx: Context, input: DataInputStream, out: DataOutputStream, tally: Tally, progress: (Long, Long) -> Unit) {
    val allowed = Permissions.hasStorage(ctx)
    if (!allowed) tally.error = "Accès aux fichiers refusé sur le nouveau téléphone"
    val scan = ArrayList<String>()
    fun flushScan() {
        if (scan.isNotEmpty()) MediaScannerConnection.scanFile(ctx, scan.toTypedArray(), null, null)
        scan.clear()
    }
    receiveFiles(
        root = Environment.getExternalStorageDirectory(), input, out, tally, progress,
        accept = { allowed }, group = { it },
        onSaved = {
            scan += it.path
            if (scan.size >= 200) flushScan()
        },
    )
    flushScan() // rend les photos visibles dans la galerie
}

fun receiveApps(ctx: Context, input: DataInputStream, out: DataOutputStream, tally: Tally, progress: (Long, Long) -> Unit) {
    val installed = ctx.packageManager.getInstalledApplications(0).mapTo(HashSet()) { it.packageName }
    receiveFiles(
        root = AppInstaller.dir(ctx), input, out, tally, progress,
        accept = { it.substringBefore('/') !in installed }, group = { it.substringBefore('/') }, onSaved = {},
    )
}

private class Incoming(val path: String, val size: Long, val modified: Long) {
    var target: File? = null
    var invalid = false
}

private fun receiveFiles(
    root: File, input: DataInputStream, out: DataOutputStream, tally: Tally, progress: (Long, Long) -> Unit,
    accept: (String) -> Boolean, group: (String) -> String, onSaved: (File) -> Unit,
) {
    val count = input.readInt()
    if (count < 0) throw IOException("Flux corrompu")
    val all = ArrayList<Incoming>()
    repeat(count) { all += Incoming(input.readUTF(), input.readLong(), input.readLong()) }

    val failed = HashSet<String>()
    val saved = HashSet<String>()
    for (f in all) {
        if (!isSafe(f.path)) {
            f.invalid = true
            failed += group(f.path)
        } else if (accept(f.path)) {
            f.target = freeTarget(File(root, f.path), f.size, f.modified)
        }
    }
    val total = all.sumOf { if (it.target != null) it.size else 0L }
    if (total > 0 && total > root.usableSpace - MARGIN) {
        tally.error = "Place insuffisante : il faut ${formatSize(total)}, il reste ${formatSize(root.usableSpace)}"
        all.forEach { it.target = null }
    }
    val needed = ByteArray((count + 7) / 8)
    all.forEachIndexed { i, f ->
        if (f.target != null) needed[i / 8] = (needed[i / 8].toInt() or (1 shl (i % 8))).toByte()
    }
    out.write(needed)
    out.flush()

    var done = 0L
    val buf = ByteArray(CHUNK)
    for ((i, f) in all.withIndex()) {
        val target = f.target ?: continue
        val part = File(target.parentFile, ".$i$PART_SUFFIX")
        // Une erreur d'écriture ne doit pas désynchroniser le flux : on continue à lire sans écrire.
        var sink: OutputStream? = try {
            target.parentFile?.mkdirs()
            part.outputStream()
        } catch (_: IOException) { null }
        var ok = sink != null
        try {
            while (true) {
                val n = input.readInt()
                if (n <= 0) {
                    if (n < 0) ok = false
                    break
                }
                if (n > buf.size) throw IOException("Flux corrompu")
                input.readFully(buf, 0, n)
                try { sink?.write(buf, 0, n) } catch (_: IOException) {
                    ok = false
                    runCatching { sink?.close() }
                    sink = null
                    part.delete() // libère la place tout de suite
                }
                done += n
                progress(done, total)
            }
            try { sink?.close() } catch (_: IOException) { ok = false }
            ok = ok && part.renameTo(target)
            if (ok) {
                target.setLastModified(f.modified)
                saved += group(f.path)
                onSaved(target)
            } else {
                failed += group(f.path)
            }
        } finally {
            runCatching { sink?.close() }
            if (part.exists()) part.delete() // liaison coupée au milieu du fichier
        }
    }
    tally.ok = (saved - failed).size
    tally.failed = failed.size
    if (tally.error == null) tally.already = all.mapTo(HashSet()) { group(it.path) }.size - (saved + failed).size
}

/** Refuse tout chemin qui sortirait du dossier de destination. */
internal fun isSafe(path: String): Boolean =
    path.isNotEmpty() && '\u0000' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

/** Emplacement libre, sans jamais écraser ; null si le même fichier est déjà là (reprise après coupure). */
private fun freeTarget(wanted: File, size: Long, modified: Long): File? {
    var f = wanted
    var n = 1
    while (f.exists()) {
        if (f.isFile && f.length() == size && kotlin.math.abs(f.lastModified() - modified) <= 2000) return null
        val ext = wanted.extension.let { if (it.isEmpty() || wanted.nameWithoutExtension.isEmpty()) "" else ".$it" }
        f = File(wanted.parentFile, "${wanted.name.removeSuffix(ext)} (${n++})$ext")
    }
    return f
}

fun formatSize(b: Long): String = when {
    b >= 1_000_000_000 -> "%.1f Go".format(b / 1e9)
    b >= 1_000_000 -> "%.0f Mo".format(b / 1e6)
    else -> "%.0f Ko".format(b / 1e3)
}
