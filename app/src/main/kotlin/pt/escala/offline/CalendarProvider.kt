package pt.escala.offline

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract.Calendars as C
import android.provider.CalendarContract.Events as E
import android.provider.CalendarContract.Colors as K
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal fun calendarPermissions(context: Context) = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/** No account access, sync-adapter fields, reminders, attendees, calendar mutations or deletes. */
internal class AndroidCalendarGateway(private val context: Context) : CalendarGateway {
    private val resolver get() = context.contentResolver
    private fun checkAccess() { if (!calendarPermissions(context)) throw SecurityException("CALENDAR_PERMISSION") }
    override fun calendars(): List<CalendarDestination> {
        checkAccess()
        return resolver.query(C.CONTENT_URI, arrayOf(C._ID, C.ACCOUNT_NAME, C.ACCOUNT_TYPE, C.CALENDAR_DISPLAY_NAME,
            C.NAME, C.OWNER_ACCOUNT, C.CALENDAR_ACCESS_LEVEL, C.SYNC_EVENTS, C.VISIBLE), null, null, C._ID)?.use { cursor ->
            buildList { while (cursor.moveToNext()) {
                check(size < 200) { "CALENDAR_LIMIT" }
                add(CalendarDestination(cursor.getLong(0), cursor.text(1), cursor.text(2), cursor.text(3), cursor.text(4),
                    cursor.text(5), cursor.getInt(6), cursor.getInt(7) == 1, cursor.getInt(8) == 1))
            } }
        } ?: error("CALENDAR_PROVIDER_UNAVAILABLE")
    }
    override fun colors(target: CalendarDestination): List<CalendarColor> {
        checkAccess()
        return resolver.query(K.CONTENT_URI,arrayOf(K.COLOR_KEY,K.COLOR),"${K.ACCOUNT_NAME}=? AND ${K.ACCOUNT_TYPE}=? AND ${K.COLOR_TYPE}=?",
            arrayOf(target.account,target.type,K.TYPE_EVENT.toString()),K.COLOR_KEY)?.use { cursor -> buildList {
                while(cursor.moveToNext()) { check(size<100); add(CalendarColor(cursor.getString(0),cursor.getInt(1))) }
            } } ?: emptyList()
    }
    private val projection = arrayOf(E._ID, E.CALENDAR_ID, E.TITLE, E.EVENT_LOCATION, E.DTSTART, E.DTEND,
        E.DESCRIPTION, E.EVENT_TIMEZONE, E.ALL_DAY, E.RRULE, E.RDATE, E.DURATION, E.DELETED,
        E.STATUS, E.HAS_ALARM, E.HAS_ATTENDEE_DATA, E.EXRULE, E.EXDATE, E.ORIGINAL_ID, E.EVENT_END_TIMEZONE,E.EVENT_COLOR_KEY)
    private fun query(selection: String, args: Array<String>, max: Int = 500): List<CalendarEvent> {
        checkAccess()
        return resolver.query(E.CONTENT_URI, projection, selection, args, E._ID)?.use { cursor ->
            buildList { while (cursor.moveToNext()) {
                check(size < max) { "EVENT_LIMIT" }
                add(CalendarEvent(cursor.getLong(0), cursor.getLong(1), CalendarFields(cursor.text(2), cursor.text(3),
                    cursor.getLong(4), cursor.getLong(5), cursor.text(6), cursor.text(7),cursor.text(20).ifBlank { null }),
                    cursor.getInt(8) == 0 && (9..12).all { if (it == 12) cursor.getInt(it) == 0 else cursor.text(it).isEmpty() } &&
                    cursor.getInt(13) != E.STATUS_CANCELED && cursor.getInt(14) == 0 && cursor.getInt(15) == 0 &&
                    cursor.text(16).isEmpty() && cursor.text(17).isEmpty() && cursor.isNull(18) &&
                    (cursor.text(19).isEmpty() || cursor.text(19) == CALENDAR_ZONE)))
            } }
        } ?: error("CALENDAR_PROVIDER_UNAVAILABLE")
    }
    override fun event(id: Long) = query("${E._ID}=? AND ${E.DELETED}=0", arrayOf(id.toString()), 1).singleOrNull()
    override fun origin(description: String) = query("${E.DESCRIPTION}=? AND ${E.DELETED}=0", arrayOf(description), 3)
    override fun nearby(calendarId: Long, from: Long, until: Long) = query(
        "${E.CALENDAR_ID}=? AND ${E.DTSTART}<? AND (${E.DTEND}>? OR ${E.DTEND} IS NULL) AND ${E.DELETED}=0",
        arrayOf(calendarId.toString(), until.toString(), from.toString()))
    private fun validate(target: CalendarDestination) {
        checkAccess()
        if (calendars().none { it == target }) throw CalendarChanged()
    }
    private fun values(fields: CalendarFields) = ContentValues().apply {
        put(E.TITLE, fields.title); put(E.EVENT_LOCATION, fields.location); put(E.DTSTART, fields.start)
        put(E.DTEND, fields.end); put(E.EVENT_TIMEZONE, fields.zone); put(E.DESCRIPTION, fields.description); put(E.ALL_DAY, 0)
        if(fields.colorKey==null) putNull(E.EVENT_COLOR_KEY) else put(E.EVENT_COLOR_KEY,fields.colorKey)
    }
    override fun insert(target: CalendarDestination, fields: CalendarFields): CalendarEvent {
        validate(target)
        if(fields.colorKey!=null && colors(target).none { it.key==fields.colorKey }) throw CalendarChanged()
        val uri = resolver.insert(E.CONTENT_URI, values(fields).apply { put(E.CALENDAR_ID, target.id) }) ?: error("EVENT_INSERT_FAILED")
        return event(ContentUris.parseId(uri)) ?: error("EVENT_READ_BACK_FAILED")
    }
    override fun update(target: CalendarDestination, before: CalendarEvent, fields: CalendarFields): CalendarEvent {
        validate(target)
        if(fields.colorKey!=null && colors(target).none { it.key==fields.colorKey }) throw CalendarChanged()
        if (!before.safe || before.calendarId != target.id || event(before.id) != before) throw CalendarChanged()
        val old = before.fields
        // Guard the write itself, not only the preceding read. Never replace a changed/moved event.
        val selection = "${E._ID}=? AND ${E.CALENDAR_ID}=? AND ${E.TITLE}=? AND ${E.EVENT_LOCATION}=? AND ${E.DTSTART}=? AND ${E.DTEND}=? AND ${E.DESCRIPTION}=? AND ${E.EVENT_TIMEZONE}=? AND ${E.ALL_DAY}=0 AND ${E.DELETED}=0 AND (${E.STATUS} IS NULL OR ${E.STATUS}!=${E.STATUS_CANCELED}) AND ${E.HAS_ALARM}=0 AND ${E.HAS_ATTENDEE_DATA}=0 AND ${E.RRULE} IS NULL AND ${E.RDATE} IS NULL AND ${E.DURATION} IS NULL AND ${E.EXRULE} IS NULL AND ${E.EXDATE} IS NULL AND ${E.ORIGINAL_ID} IS NULL AND (${E.EVENT_END_TIMEZONE} IS NULL OR ${E.EVENT_END_TIMEZONE}=?)"
        val colorGuard=if(old.colorKey==null) " AND (${E.EVENT_COLOR_KEY} IS NULL OR ${E.EVENT_COLOR_KEY}='')" else " AND ${E.EVENT_COLOR_KEY}=?"
        var args = arrayOf(before.id.toString(), target.id.toString(), old.title, old.location, old.start.toString(),
            old.end.toString(), old.description, old.zone, CALENDAR_ZONE)
        if(old.colorKey!=null) args += old.colorKey
        if (resolver.update(E.CONTENT_URI, values(fields), selection+colorGuard, args) != 1) throw CalendarChanged()
        return event(before.id) ?: error("EVENT_READ_BACK_FAILED")
    }
    private fun Cursor.text(index: Int) = if (isNull(index)) "" else getString(index)
}

/** Separate private file; settings schema and existing installations are preserved. Corruption fails closed. */
internal class FileCalendarLinks(private val directory: File) : CalendarLinkStore {
    private val file get() = File(directory, "calendar-links-v1.json")
    override fun load(): List<CalendarLink> {
        if (!file.exists()) return emptyList()
        val root = JSONObject(file.readText(Charsets.UTF_8)); check(root.getInt("schema") == 1)
        val rows = root.getJSONArray("links")
        return (0 until rows.length()).map { i -> rows.getJSONObject(i).let { j ->
            CalendarLink(j.getString("token"), readTarget(j.getJSONObject("target")), j.getString("group"),
                j.getString("evidence"), j.getString("stableId"), if (j.isNull("eventId")) null else j.getLong("eventId"),
                readFields(j.getJSONObject("imported")), if (j.isNull("pending")) null else readFields(j.getJSONObject("pending")), j.optBoolean("retired"))
        } }
    }
    override fun save(links: List<CalendarLink>) {
        val data = JSONObject().put("schema", 1).put("links", JSONArray(links.map { l -> JSONObject()
            .put("token", l.token).put("target", targetJson(l.target)).put("group", l.group).put("evidence", l.evidence)
            .put("stableId", l.stableId).put("eventId", l.eventId ?: JSONObject.NULL).put("imported", fieldsJson(l.imported))
            .put("pending", l.pending?.let(::fieldsJson) ?: JSONObject.NULL).put("retired", l.retired) }))
        directory.mkdirs()
        val pending = File.createTempFile("calendar-", ".pending", directory)
        try {
            pending.outputStream().use { it.write(data.toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { pending.delete() }
    }
    private fun targetJson(c: CalendarDestination) = JSONObject().put("id", c.id).put("account", c.account).put("type", c.type)
        .put("name", c.name).put("internalName", c.internalName).put("owner", c.owner).put("access", c.access).put("sync", c.sync).put("visible", c.visible)
    private fun readTarget(j: JSONObject) = CalendarDestination(j.getLong("id"), j.getString("account"), j.getString("type"),
        j.getString("name"), j.getString("internalName"), j.getString("owner"), j.getInt("access"), j.getBoolean("sync"), j.getBoolean("visible"))
    private fun fieldsJson(f: CalendarFields) = JSONObject().put("title", f.title).put("location", f.location).put("start", f.start)
        .put("end", f.end).put("description", f.description).put("zone", f.zone).put("colorKey",f.colorKey ?: JSONObject.NULL)
    private fun readFields(j: JSONObject) = CalendarFields(j.getString("title"), j.getString("location"), j.getLong("start"),
        j.getLong("end"), j.getString("description"), j.getString("zone"),if(j.isNull("colorKey")) null else j.getString("colorKey"))
}
