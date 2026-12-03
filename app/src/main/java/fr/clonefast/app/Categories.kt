package fr.clonefast.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import org.json.JSONObject

/** L'ordre est celui du transfert : le plus précieux et le plus léger d'abord. */
enum class Category(val label: String, val detail: String) {
    CONTACTS("Contacts", "Noms, numéros, e-mails, photos"),
    SMS("SMS", "Toutes les conversations"),
    MMS("MMS", "Messages avec photos et groupes"),
    CALLS("Journal d'appels", "Reçus, émis, manqués"),
    CALENDAR("Agenda", "Événements enregistrés sur le téléphone"),
    FILES("Photos, vidéos et fichiers", "Musique, documents, téléchargements, carte SD"),
    APPS("Applications", "À installer ensuite sur le nouveau téléphone"),
}

/** Bilan d'une catégorie, calculé par le téléphone qui reçoit. */
class Tally(var ok: Int = 0, var already: Int = 0, var failed: Int = 0, var error: String? = null) {
    fun toJson(): JSONObject =
        JSONObject().put("ok", ok).put("already", already).put("failed", failed).put("error", error)

    companion object {
        fun of(j: JSONObject) = Tally(j.getInt("ok"), j.getInt("already"), j.getInt("failed"), j.str("error"))
    }
}

/** Données lues/écrites via un fournisseur Android, échangées sous forme d'enregistrements JSON. */
interface RecordSource {
    fun count(ctx: Context): Int
    fun export(ctx: Context, emit: (JSONObject) -> Unit)

    /** Prépare l'import ; lève une exception si l'autorisation manque. */
    fun importer(ctx: Context, tally: Tally): Importer
}

interface Importer {
    fun add(record: JSONObject)
    fun finish() {}
}

fun sourceFor(c: Category): RecordSource? = when (c) {
    Category.CONTACTS -> ContactsSource
    Category.SMS -> SmsSource
    Category.MMS -> MmsSource
    Category.CALLS -> CallsSource
    Category.CALENDAR -> CalendarSource
    Category.FILES, Category.APPS -> null
}

inline fun Context.queryEach(
    uri: Uri, cols: Array<String>?, where: String? = null, args: Array<String>? = null,
    order: String? = null, block: (Cursor) -> Unit,
) {
    val c = contentResolver.query(uri, cols, where, args, order)
        ?: throw IllegalStateException("Données inaccessibles")
    c.use { while (it.moveToNext()) block(it) }
}

fun Context.countOf(uri: Uri, where: String? = null, args: Array<String>? = null): Int =
    contentResolver.query(uri, arrayOf("_id"), where, args, null)?.use { it.count } ?: 0

/** Copie les colonnes non nulles et non binaires dans un objet JSON (tout en texte). */
fun Cursor.toJson(cols: Array<String>): JSONObject {
    val j = JSONObject()
    for (name in cols) {
        val i = getColumnIndex(name)
        if (i >= 0 && !isNull(i) && getType(i) != Cursor.FIELD_TYPE_BLOB) j.put(name, getString(i))
    }
    return j
}

fun JSONObject.toValues(cols: Array<String>): ContentValues {
    val v = ContentValues()
    for (name in cols) if (!isNull(name)) v.put(name, getString(name))
    return v
}

fun JSONObject.str(name: String): String? = if (isNull(name)) null else getString(name)

/** Insère par lots et compte ce qui a réellement été ajouté. */
class BatchInserter(private val ctx: Context, private val uri: Uri, private val tally: Tally) {
    private val before = ctx.countOf(uri)
    private val pending = ArrayList<ContentValues>()
    private var submitted = 0

    fun add(v: ContentValues) {
        pending += v
        if (pending.size >= 100) flush()
    }

    private fun flush() {
        if (pending.isEmpty()) return
        val batch = pending.toTypedArray()
        pending.clear()
        val start = ctx.countOf(uri)
        submitted += batch.size
        try {
            ctx.contentResolver.bulkInsert(uri, batch)
        } catch (e: Exception) {
            // Le lot s'est arrêté sur une ligne refusée : on reprend après celles déjà écrites.
            val done = (ctx.countOf(uri) - start).coerceIn(0, batch.size)
            for (v in batch.drop(done)) runCatching { ctx.contentResolver.insert(uri, v) }
        }
    }

    fun finish() {
        flush()
        val added = (ctx.countOf(uri) - before).coerceIn(0, submitted)
        tally.ok += added
        tally.failed += submitted - added
    }
}
