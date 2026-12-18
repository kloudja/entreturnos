package pt.escala.offline

import escala.OperatingCalendarPolicy
import escala.PresetRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.time.*

private fun rateJson(points: List<RatePoint>) = JSONArray(points.map { JSONObject().put("date", it.date.toString()).put("cents", it.cents) })
private fun readRates(array: JSONArray): List<RatePoint> = (0 until array.length()).map { i ->
    array.getJSONObject(i).let { RatePoint(LocalDate.parse(it.getString("date")), it.getLong("cents")) }
}.also { points -> require(points.isNotEmpty() && points.map { it.date }.distinct().size == points.size && points.all { it.cents in -1..999999 && it.date >= RATE_BEGIN }) }.sortedBy { it.date }

fun encodePersonal(value: PersonalState): String {
    val places = JSONObject()
    value.places.toSortedMap().forEach { (id, p) ->
        val obj = JSONObject()
            .put("enabled", p.enabled)
            .put("name", p.name)
            .put("address", p.address)
            .put("maps", p.mapsUrl)
            .put("palette", p.palette)
            .put("rates", p.rates?.let(::rateJson) ?: JSONObject.NULL)
            .put("googleAccount", p.googleAccount ?: JSONObject.NULL)
            .put("googleColor", p.googleColor ?: JSONObject.NULL)
            .put("googleArgb", p.googleArgb ?: JSONObject.NULL)
            .put("exactName", p.exactName)
            .put("presetId", p.presetId ?: JSONObject.NULL)
            .put("unpaidBreak", p.unpaidBreakMinutes ?: JSONObject.NULL)
            .put("calendarPolicy", p.calendarPolicy.name)
        places.put(id.toString(), obj)
    }
    val edits = value.edits.map { e -> JSONObject().put("id",e.id).put("group",e.group).put("evidence",e.evidence).put("stableId",e.stableId)
        .put("start",e.originalStart.toString()).put("end",e.originalEnd.toString()).put("attendance",e.attendance.name).put("note",e.note)
        .put("extras",JSONArray(e.extras.map { JSONObject().put("start",it.start.toString()).put("end",it.end.toString()) })) }
    return JSONObject().put("schema", 2).put("global", rateJson(value.globalRates)).put("places", places).put("edits", JSONArray(edits)).toString()
}

/** Reads both legacy schema 1 (2 slots) and schema 2 (N workplaces, presets, calendar policies) losslessly. */
fun decodePersonal(text: String?, a: Long, b: Long): PersonalState {
    if (text == null) return PersonalState.legacy(a, b)
    val j = JSONObject(text)
    val schema = j.getInt("schema")
    require(schema in setOf(1, 2))
    val placesObj = j.getJSONObject("places")
    val rows = j.getJSONArray("edits")
    val slotIds = if (schema == 1) {
        listOf(1, 2)
    } else {
        placesObj.keys().asSequence().map { key ->
            key.toIntOrNull()?.takeIf { it in 1..MAX_WORKPLACES } ?: throw IllegalArgumentException("Invalid place slot: $key")
        }.toSortedSet().also { require(it.isNotEmpty()) }.toList()
    }
    val decodedPlaces = LinkedHashMap<Int, PlacePreference>()
    for (id in slotIds) {
        val p = placesObj.getJSONObject(id.toString())
        val exactName = p.optString("exactName", "")
        val unpaidBreakMinutes = if (!p.has("unpaidBreak") || p.isNull("unpaidBreak")) null else p.getInt("unpaidBreak")
        val presetId = if (!p.has("presetId") || p.isNull("presetId")) null else p.getString("presetId").takeIf { it.isNotBlank() }
        val calendarPolicy = p.optString("calendarPolicy", "").takeIf { it.isNotBlank() }
            ?.let { OperatingCalendarPolicy.valueOf(it) }
            ?: OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS
        decodedPlaces[id] = PlacePreference(
            enabled = p.getBoolean("enabled"),
            name = p.getString("name"),
            address = p.getString("address"),
            mapsUrl = p.getString("maps"),
            palette = p.getInt("palette"),
            rates = if (p.isNull("rates")) null else readRates(p.getJSONArray("rates")),
            googleAccount = if (p.isNull("googleAccount")) null else p.getString("googleAccount"),
            googleColor = if (p.isNull("googleColor")) null else p.getString("googleColor"),
            googleArgb = if (p.isNull("googleArgb")) null else p.getInt("googleArgb"),
            exactName = exactName,
            unpaidBreakMinutes = unpaidBreakMinutes,
            presetId = presetId,
            calendarPolicy = calendarPolicy,
        ).also(::validatePlace)
    }
    val decodedEdits = (0 until rows.length()).map { n ->
        val e = rows.getJSONObject(n); val extras = e.getJSONArray("extras")
        ShiftEdit(
            e.getString("id"), e.getString("group"), e.getString("evidence"), e.getString("stableId"),
            LocalDateTime.parse(e.getString("start")), LocalDateTime.parse(e.getString("end")),
            Attendance.valueOf(e.getString("attendance")),
            (0 until extras.length()).map { i -> extras.getJSONObject(i).let { ExtraPeriod(LocalTime.parse(it.getString("start")), LocalTime.parse(it.getString("end"))) } },
            e.getString("note"),
        ).also(::validateEdit)
    }.also { require(it.map { e -> e.id }.distinct().size == it.size) }
    return PersonalState(
        globalRates = readRates(j.getJSONArray("global")).also { require(it.all { p -> p.cents >= 0 }) },
        places = decodedPlaces,
        edits = decodedEdits,
    )
}

fun validatePlace(p: PlacePreference) {
    require(p.name.length <= 80 && p.address.length <= 300 && p.mapsUrl.length <= 2048 && validMapsUrl(p.mapsUrl) && p.palette in 0..5)
    require(p.exactName.length <= 200)
    require(p.unpaidBreakMinutes == null || p.unpaidBreakMinutes in 0..240)
    require(p.presetId == null || PresetRegistry.find(p.presetId) != null)
    require((p.googleAccount == null) == (p.googleColor == null))
    if (p.googleColor != null) require(p.googleColor.isNotBlank() && !p.googleAccount.isNullOrBlank() && p.googleArgb != null)
    p.rates?.let { rates -> require(rates.isNotEmpty() && rates.map { it.date }.distinct().size == rates.size && rates.all { it.date >= RATE_BEGIN && it.cents in -1..999999 }) }
}

fun validateEdit(e: ShiftEdit) {
    require(e.id.isNotBlank() && e.group.isNotBlank() && e.stableId.isNotBlank() && e.originalEnd > e.originalStart)
    require(e.note.length <= 4000 && e.extras.size <= 10 && e.extras.all { it.start != it.end } && e.extraMinutes <= 1440)
}
