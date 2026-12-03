package fr.clonefast.app

import android.content.Context
import android.net.Uri
import android.provider.CallLog.Calls
import android.provider.Telephony
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

private fun requireSmsRole(ctx: Context) {
    if (!SmsRole.isDefault(ctx)) {
        throw IllegalStateException("Non importés : l'application n'a pas été choisie comme application SMS par défaut")
    }
}

object SmsSource : RecordSource {
    private val URI: Uri = Telephony.Sms.CONTENT_URI
    private val COLS = arrayOf("address", "body", "date", "date_sent", "type", "read")
    private const val NOT_DRAFT = "type != 3 AND address IS NOT NULL"

    override fun count(ctx: Context) = ctx.countOf(URI, NOT_DRAFT)

    override fun export(ctx: Context, emit: (JSONObject) -> Unit) =
        ctx.queryEach(URI, COLS, NOT_DRAFT, order = "date ASC") { emit(it.toJson(COLS)) }

    private fun key(address: String?, date: String?, body: String?) = "$address|$date|${body.hashCode()}"

    override fun importer(ctx: Context, tally: Tally): Importer {
        requireSmsRole(ctx)
        val existing = HashSet<String>()
        ctx.queryEach(URI, arrayOf("address", "date", "body")) {
            existing += key(it.getString(0), it.getString(1), it.getString(2))
        }
        val out = BatchInserter(ctx, URI, tally)
        return object : Importer {
            override fun add(record: JSONObject) {
                if (key(record.str("address"), record.str("date"), record.str("body")) in existing) {
                    tally.already++
                    return
                }
                val v = record.toValues(COLS)
                // « En attente d'envoi » devient « échec » : rien ne doit repartir du nouveau téléphone.
                if (record.optString("type") in setOf("4", "6")) v.put("type", 5)
                v.put("seen", 1)
                out.add(v)
            }

            override fun finish() = out.finish()
        }
    }
}

object MmsSource : RecordSource {
    private val URI: Uri = Uri.parse("content://mms")
    private val PART: Uri = Uri.parse("content://mms/part")
    private val COLS = arrayOf("date", "date_sent", "msg_box", "read", "sub", "sub_cs", "m_type", "ct_t", "v", "tr_id")
    private val PART_COLS = arrayOf("seq", "ct", "name", "chset", "cd", "fn", "cid", "cl", "text")
    private val ADDR_COLS = arrayOf("address", "type", "charset")
    private const val WHERE = "msg_box IN (1,2) AND m_type IN (128,132)" // reçus et envoyés, déjà téléchargés
    private const val MAX_PART = 8_000_000
    private const val SELF = "insert-address-token"
    private const val FROM = 137
    private const val TO = 151

    override fun count(ctx: Context) = ctx.countOf(URI, WHERE)

    override fun export(ctx: Context, emit: (JSONObject) -> Unit) {
        val threads = threadRecipients(ctx)
        ctx.queryEach(URI, arrayOf("_id", "thread_id") + COLS, WHERE, order = "date ASC") { c ->
            val id = c.getLong(0)
            val otherSide = if (c.getInt(c.getColumnIndexOrThrow("msg_box")) == 1) FROM else TO
            val addrs = JSONArray()
            val people = LinkedHashSet<String>()
            ctx.queryEach(Uri.parse("content://mms/$id/addr"), ADDR_COLS) { a ->
                addrs.put(a.toJson(ADDR_COLS))
                val address = a.getString(0)
                if (address != null && address != SELF && a.getInt(1) == otherSide) people += address
            }
            val parts = JSONArray()
            ctx.queryEach(PART, arrayOf("_id") + PART_COLS, "mid = ?", arrayOf(id.toString())) { p ->
                val j = p.toJson(PART_COLS)
                if (j.optString("ct") !in setOf("text/plain", "application/smil")) {
                    runCatching {
                        ctx.contentResolver.openInputStream(Uri.withAppendedPath(PART, p.getString(0)))
                            ?.use { it.readBytes() }
                    }.getOrNull()?.takeIf { it.size <= MAX_PART }
                        ?.let { j.put("bytes", Base64.encodeToString(it, Base64.NO_WRAP)) }
                }
                parts.put(j)
            }
            emit(
                c.toJson(COLS).put("addrs", addrs).put("parts", parts)
                    .put("people", JSONArray(threads[c.getLong(1)] ?: people.toList())),
            )
        }
    }

    /** thread_id → numéros de la conversation (indispensable pour reformer les groupes). */
    private fun threadRecipients(ctx: Context): Map<Long, List<String>> = runCatching {
        val canonical = HashMap<String, String>()
        ctx.queryEach(Uri.parse("content://mms-sms/canonical-addresses"), null) {
            val address = it.getString(it.getColumnIndexOrThrow("address"))
            if (address != null) canonical[it.getString(it.getColumnIndexOrThrow("_id"))] = address
        }
        val map = HashMap<Long, List<String>>()
        ctx.queryEach(
            Uri.parse("content://mms-sms/conversations?simple=true"), arrayOf("_id", "recipient_ids"),
        ) {
            val people = it.getString(1).orEmpty().split(" ").mapNotNull { id -> canonical[id] }
            if (people.isNotEmpty()) map[it.getLong(0)] = people
        }
        map
    }.getOrDefault(HashMap())

    private fun key(date: String?, box: String?, tr: String?) = "$date|$box|${tr.orEmpty()}"

    override fun importer(ctx: Context, tally: Tally): Importer {
        requireSmsRole(ctx)
        val cr = ctx.contentResolver
        val existing = HashSet<String>()
        ctx.queryEach(URI, arrayOf("date", "msg_box", "tr_id")) {
            existing += key(it.getString(0), it.getString(1), it.getString(2))
        }
        return object : Importer {
            override fun add(record: JSONObject) {
                if (key(record.str("date"), record.str("msg_box"), record.str("tr_id")) in existing) {
                    tally.already++
                    return
                }
                val people = record.getJSONArray("people").let { a -> (0 until a.length()).map(a::getString).toSet() }
                val v = record.toValues(COLS)
                v.put("seen", 1)
                if (people.isNotEmpty()) v.put("thread_id", Telephony.Threads.getOrCreateThreadId(ctx, people))
                val msg = cr.insert(URI, v) ?: throw IllegalStateException("MMS refusé")
                try {
                    insertContent(msg.lastPathSegment!!, record)
                } catch (e: Exception) {
                    // Pas de MMS à moitié importé : il serait ensuite pris pour « déjà présent ».
                    runCatching { cr.delete(msg, null, null) }
                    throw e
                }
                tally.ok++
            }

            private fun insertContent(id: String, record: JSONObject) {
                val parts = record.getJSONArray("parts")
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    val uri = cr.insert(Uri.parse("content://mms/$id/part"), p.toValues(PART_COLS))
                        ?: throw IllegalStateException("Pièce jointe refusée")
                    val bytes = p.str("bytes") ?: continue
                    val out = cr.openOutputStream(uri) ?: throw IllegalStateException("Pièce jointe refusée")
                    out.use { it.write(Base64.decode(bytes, Base64.NO_WRAP)) }
                }
                val addrs = record.getJSONArray("addrs")
                for (i in 0 until addrs.length()) {
                    cr.insert(Uri.parse("content://mms/$id/addr"), addrs.getJSONObject(i).toValues(ADDR_COLS))
                }
            }
        }
    }
}

object CallsSource : RecordSource {
    private val COLS = arrayOf(
        Calls.NUMBER, Calls.NUMBER_PRESENTATION, Calls.TYPE, Calls.DATE, Calls.DURATION,
        Calls.CACHED_NAME, Calls.COUNTRY_ISO,
    )
    private const val WHERE = "type != 4" // la messagerie vocale demande une autorisation système

    override fun count(ctx: Context) = ctx.countOf(Calls.CONTENT_URI, WHERE)

    override fun export(ctx: Context, emit: (JSONObject) -> Unit) =
        ctx.queryEach(Calls.CONTENT_URI, COLS, WHERE, order = "date ASC") { emit(it.toJson(COLS)) }

    private fun key(number: String?, date: String?) = "${number.orEmpty()}|$date"

    override fun importer(ctx: Context, tally: Tally): Importer {
        val existing = HashSet<String>()
        ctx.queryEach(Calls.CONTENT_URI, arrayOf(Calls.NUMBER, Calls.DATE)) {
            existing += key(it.getString(0), it.getString(1))
        }
        val out = BatchInserter(ctx, Calls.CONTENT_URI, tally)
        return object : Importer {
            override fun add(record: JSONObject) {
                if (key(record.str(Calls.NUMBER), record.str(Calls.DATE)) in existing) {
                    tally.already++
                    return
                }
                val v = record.toValues(COLS)
                v.put(Calls.NEW, 0)
                v.put(Calls.IS_READ, 1)
                out.add(v)
            }

            override fun finish() = out.finish()
        }
    }
}
