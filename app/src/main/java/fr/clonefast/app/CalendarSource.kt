package fr.clonefast.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Seuls les agendas enregistrés sur le téléphone sont copiés. Ceux d'un compte (Google, Exchange…)
 * reviennent d'eux-mêmes à la connexion du compte ; les copier créerait des doublons.
 */
object CalendarSource : RecordSource {
    private val SYNCED = listOf(
        "com.google", "exchange", "outlook", "microsoft", "davdroid", "davx5", "caldav", "yahoo", "icloud",
    )
    private val COLS = arrayOf(
        Events.TITLE, Events.DESCRIPTION, Events.EVENT_LOCATION, Events.DTSTART, Events.DTEND, Events.DURATION,
        Events.EVENT_TIMEZONE, Events.EVENT_END_TIMEZONE, Events.ALL_DAY, Events.RRULE, Events.RDATE,
        Events.EXRULE, Events.EXDATE, Events.AVAILABILITY, Events.ACCESS_LEVEL, Events.HAS_ALARM, Events.EVENT_COLOR,
    )
    private val REMINDER_COLS = arrayOf(Reminders.MINUTES, Reminders.METHOD)
    private const val ACCOUNT = "Ancien téléphone"

    private fun where(ctx: Context): String {
        val ids = ArrayList<Long>()
        ctx.queryEach(Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.ACCOUNT_TYPE)) { c ->
            val type = c.getString(1).orEmpty().lowercase()
            if (SYNCED.none { it in type }) ids += c.getLong(0)
        }
        return "deleted = 0 AND calendar_id IN (${ids.joinToString(",").ifEmpty { "-1" }})"
    }

    override fun count(ctx: Context) = ctx.countOf(Events.CONTENT_URI, where(ctx))

    override fun export(ctx: Context, emit: (JSONObject) -> Unit) {
        val where = where(ctx)
        // Occurrence modifiée d'une série : on l'exclut de la série et on l'envoie comme événement isolé.
        val excluded = HashMap<Long, MutableList<String>>()
        ctx.queryEach(
            Events.CONTENT_URI,
            arrayOf(Events.ORIGINAL_ID, Events.ORIGINAL_INSTANCE_TIME, Events.ORIGINAL_ALL_DAY),
            "$where AND ${Events.ORIGINAL_ID} IS NOT NULL",
        ) { c ->
            val f = SimpleDateFormat(if (c.getInt(2) == 1) "yyyyMMdd" else "yyyyMMdd'T'HHmmss'Z'", Locale.US)
            f.timeZone = TimeZone.getTimeZone("UTC")
            excluded.getOrPut(c.getLong(0)) { ArrayList() } += f.format(Date(c.getLong(1)))
        }
        ctx.queryEach(Events.CONTENT_URI, arrayOf(Events._ID, Events.ORIGINAL_ID, Events.STATUS) + COLS, where) { c ->
            val cancelledException = !c.isNull(1) && !c.isNull(2) && c.getInt(2) == Events.STATUS_CANCELED
            if (cancelledException) return@queryEach
            val id = c.getLong(0)
            val j = c.toJson(COLS)
            excluded[id]?.let { dates ->
                val all = listOfNotNull(j.str(Events.EXDATE)?.ifEmpty { null }) + dates
                j.put(Events.EXDATE, all.joinToString(","))
            }
            val reminders = JSONArray()
            ctx.queryEach(
                Reminders.CONTENT_URI, REMINDER_COLS, "${Reminders.EVENT_ID} = ?", arrayOf(id.toString()),
            ) { r -> reminders.put(r.toJson(REMINDER_COLS)) }
            emit(j.put("reminders", reminders))
        }
    }

    private fun localCalendar(ctx: Context): Long {
        ctx.queryEach(
            Calendars.CONTENT_URI, arrayOf(Calendars._ID),
            "${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.ACCOUNT_TYPE} = ?",
            arrayOf(ACCOUNT, CalendarContract.ACCOUNT_TYPE_LOCAL),
        ) { return it.getLong(0) }
        val uri = Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(Calendars.ACCOUNT_NAME, ACCOUNT)
            .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()
        val values = ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, ACCOUNT)
            put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(Calendars.NAME, ACCOUNT)
            put(Calendars.CALENDAR_DISPLAY_NAME, ACCOUNT)
            put(Calendars.CALENDAR_COLOR, 0xFF0B5D57.toInt())
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.OWNER_ACCOUNT, ACCOUNT)
            put(Calendars.VISIBLE, 1)
            put(Calendars.SYNC_EVENTS, 1)
        }
        val created = ctx.contentResolver.insert(uri, values)
            ?: throw IllegalStateException("Agenda refusé par le téléphone")
        return ContentUris.parseId(created)
    }

    private fun key(title: String?, start: String?) = "${title.orEmpty()}|$start"

    override fun importer(ctx: Context, tally: Tally): Importer {
        val existing = HashSet<String>()
        ctx.queryEach(Events.CONTENT_URI, arrayOf(Events.TITLE, Events.DTSTART), "deleted = 0") {
            existing += key(it.getString(0), it.getString(1))
        }
        val calendar by lazy { localCalendar(ctx) } // pas d'agenda vide s'il n'y a rien à importer
        return object : Importer {
            override fun add(record: JSONObject) {
                if (key(record.str(Events.TITLE), record.str(Events.DTSTART)) in existing) {
                    tally.already++
                    return
                }
                val v = record.toValues(COLS)
                v.put(Events.CALENDAR_ID, calendar)
                if (!v.containsKey(Events.EVENT_TIMEZONE)) v.put(Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                fixDuration(v)
                val uri = ctx.contentResolver.insert(Events.CONTENT_URI, v)
                    ?: throw IllegalStateException("Événement refusé")
                val id = ContentUris.parseId(uri)
                val reminders = record.getJSONArray("reminders")
                for (i in 0 until reminders.length()) {
                    val r = reminders.getJSONObject(i).toValues(REMINDER_COLS)
                    r.put(Reminders.EVENT_ID, id)
                    ctx.contentResolver.insert(Reminders.CONTENT_URI, r)
                }
                tally.ok++
            }
        }
    }

    /** Android exige DURATION (et pas DTEND) pour une série, et l'inverse sinon. */
    private fun fixDuration(v: ContentValues) {
        val start = v.getAsLong(Events.DTSTART) ?: 0
        if (!v.getAsString(Events.RRULE).isNullOrEmpty() || !v.getAsString(Events.RDATE).isNullOrEmpty()) {
            if (!v.containsKey(Events.DURATION)) {
                val seconds = ((v.getAsLong(Events.DTEND) ?: start) - start) / 1000
                v.put(Events.DURATION, "P${seconds.coerceAtLeast(0)}S")
            }
            v.remove(Events.DTEND)
        } else if (v.containsKey(Events.DTEND)) {
            v.remove(Events.DURATION)
        } else if (!v.containsKey(Events.DURATION)) {
            v.put(Events.DTEND, start)
        }
    }
}
