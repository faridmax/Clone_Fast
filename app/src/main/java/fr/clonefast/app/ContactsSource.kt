package fr.clonefast.app

import android.content.ContentProviderOperation
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import android.provider.ContactsContract.CommonDataKinds as Kind

object ContactsSource : RecordSource {
    private val MIMES = setOf(
        Kind.StructuredName.CONTENT_ITEM_TYPE, Kind.Phone.CONTENT_ITEM_TYPE, Kind.Email.CONTENT_ITEM_TYPE,
        Kind.StructuredPostal.CONTENT_ITEM_TYPE, Kind.Organization.CONTENT_ITEM_TYPE,
        Kind.Note.CONTENT_ITEM_TYPE, Kind.Event.CONTENT_ITEM_TYPE, Kind.Website.CONTENT_ITEM_TYPE,
        Kind.Nickname.CONTENT_ITEM_TYPE, Kind.Relation.CONTENT_ITEM_TYPE, Kind.Im.CONTENT_ITEM_TYPE,
    )
    private val DATA = Array(14) { "data${it + 1}" }
    private const val MAX_PHOTO = 500_000 // au-delà, la transaction Binder (1 Mo) échouerait

    override fun count(ctx: Context) = ctx.countOf(ContactsContract.Contacts.CONTENT_URI)

    override fun export(ctx: Context, emit: (JSONObject) -> Unit) {
        var current = -1L
        var json = JSONObject()
        var rows = JSONArray()
        val seen = HashSet<String>()

        fun flush() {
            if (current < 0 || rows.length() == 0) return
            photo(ctx, current)?.let { json.put("photo", Base64.encodeToString(it, Base64.NO_WRAP)) }
            emit(json.put("rows", rows))
        }

        // On part des contacts fusionnés : un même contact Google + WhatsApp n'est envoyé qu'une fois.
        ctx.queryEach(
            Data.CONTENT_URI,
            arrayOf(Data.CONTACT_ID, Data.MIMETYPE, Data.DISPLAY_NAME_PRIMARY, Data.STARRED) + DATA,
            order = "${Data.CONTACT_ID}, ${Data.IS_SUPER_PRIMARY} DESC, ${Data._ID}",
        ) { c ->
            val id = c.getLong(0)
            if (id != current) {
                flush()
                current = id
                seen.clear()
                rows = JSONArray()
                json = JSONObject().put("name", c.getString(2) ?: "").put("starred", c.getInt(3))
            }
            val mime = c.getString(1)
            if (mime in MIMES) {
                val row = c.toJson(DATA)
                val key = when (mime) {
                    Kind.StructuredName.CONTENT_ITEM_TYPE -> mime // un seul nom par contact
                    Kind.Phone.CONTENT_ITEM_TYPE -> mime + phoneKey(row.optString("data1"))
                    else -> mime + row.optString("data1") + "|" + row.optString("data2")
                }
                if (row.length() > 0 && seen.add(key)) rows.put(row.put("mime", mime))
            }
        }
        flush()
    }

    private fun photo(ctx: Context, contactId: Long): ByteArray? {
        val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, contactId.toString())
        for (large in listOf(true, false)) {
            val bytes = runCatching {
                ContactsContract.Contacts.openContactPhotoInputStream(ctx.contentResolver, uri, large)
                    ?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty() && bytes.size <= MAX_PHOTO) return bytes
        }
        return null
    }

    private fun phoneKey(n: String): String {
        val digits = n.filter { it.isDigit() }
        return if (digits.isEmpty()) n else digits.takeLast(9) // 06… et +336… sont le même numéro
    }

    private class Identity(val name: String) {
        private val ids = sortedSetOf<String>()

        fun add(mime: String, value: String?) {
            if (value.isNullOrBlank()) return
            when (mime) {
                Kind.Phone.CONTENT_ITEM_TYPE -> ids += phoneKey(value)
                Kind.Email.CONTENT_ITEM_TYPE -> ids += value.trim().lowercase()
            }
        }

        fun key() = name.trim().lowercase() + "|" + ids.joinToString(",")
    }

    override fun importer(ctx: Context, tally: Tally): Importer {
        val existing = HashMap<Long, Identity>()
        ctx.queryEach(
            Data.CONTENT_URI, arrayOf(Data.CONTACT_ID, Data.DISPLAY_NAME_PRIMARY, Data.MIMETYPE, "data1"),
        ) { c ->
            val mime = c.getString(2)
            if (mime in MIMES) {
                existing.getOrPut(c.getLong(0)) { Identity(c.getString(1) ?: "") }.add(mime, c.getString(3))
            }
        }
        val keys = existing.values.mapTo(HashSet()) { it.key() }

        return object : Importer {
            override fun add(record: JSONObject) {
                val rows = record.getJSONArray("rows")
                val id = Identity(record.optString("name"))
                for (i in 0 until rows.length()) {
                    rows.getJSONObject(i).let { id.add(it.getString("mime"), it.str("data1")) }
                }
                if (id.key() in keys) {
                    tally.already++
                    return
                }
                val ops = ArrayList<ContentProviderOperation>()
                // Sans compte : le contact est enregistré sur le téléphone.
                ops += ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                    .withValue(RawContacts.ACCOUNT_TYPE, null).withValue(RawContacts.ACCOUNT_NAME, null)
                    .withValue(RawContacts.STARRED, record.optInt("starred")).build()
                for (i in 0 until rows.length()) {
                    val r = rows.getJSONObject(i)
                    val mime = r.getString("mime")
                    if (mime !in MIMES) continue
                    ops += ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                        .withValue(Data.MIMETYPE, mime).withValues(r.toValues(DATA)).build()
                }
                record.str("photo")?.let {
                    ops += ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                        .withValue(Data.MIMETYPE, Kind.Photo.CONTENT_ITEM_TYPE)
                        .withValue(Kind.Photo.PHOTO, Base64.decode(it, Base64.NO_WRAP)).build()
                }
                ctx.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                keys += id.key()
                tally.ok++
            }
        }
    }
}
