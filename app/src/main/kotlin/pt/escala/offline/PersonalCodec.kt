package pt.escala.offline

import org.json.JSONArray
import org.json.JSONObject
import java.time.*

private fun rateJson(points: List<RatePoint>) = JSONArray(points.map { JSONObject().put("date", it.date.toString()).put("cents", it.cents) })
private fun readRates(array: JSONArray): List<RatePoint> = (0 until array.length()).map { i ->
    array.getJSONObject(i).let { RatePoint(LocalDate.parse(it.getString("date")), it.getLong("cents")) }
}.also { points -> require(points.isNotEmpty() && points.map { it.date }.distinct().size == points.size && points.all { it.cents in -1..999999 && it.date >= RATE_BEGIN }) }.sortedBy { it.date }
fun encodePersonal(value: PersonalState): String {
    val places = JSONObject()
    value.places.forEach { (id,p) -> places.put(id.toString(), JSONObject().put("enabled", p.enabled).put("name", p.name)
        .put("address", p.address).put("maps", p.mapsUrl).put("palette", p.palette).put("rates", p.rates?.let(::rateJson) ?: JSONObject.NULL)
        .put("googleAccount", p.googleAccount ?: JSONObject.NULL).put("googleColor", p.googleColor ?: JSONObject.NULL).put("googleArgb", p.googleArgb ?: JSONObject.NULL)) }
    val edits = value.edits.map { e -> JSONObject().put("id",e.id).put("group",e.group).put("evidence",e.evidence).put("stableId",e.stableId)
        .put("start",e.originalStart.toString()).put("end",e.originalEnd.toString()).put("attendance",e.attendance.name).put("note",e.note)
        .put("extras",JSONArray(e.extras.map { JSONObject().put("start",it.start.toString()).put("end",it.end.toString()) })) }
    return JSONObject().put("schema",1).put("global",rateJson(value.globalRates)).put("places",places).put("edits",JSONArray(edits)).toString()
}
fun decodePersonal(text: String?, a: Long, b: Long): PersonalState {
    if (text == null) return PersonalState.legacy(a,b)
    val j = JSONObject(text); require(j.getInt("schema") == 1)
    val places = j.getJSONObject("places")
    val rows = j.getJSONArray("edits")
    return PersonalState(readRates(j.getJSONArray("global")).also { require(it.all { p -> p.cents >= 0 }) }, (1..2).associateWith { id ->
        val p=places.getJSONObject(id.toString())
        PlacePreference(p.getBoolean("enabled"),p.getString("name"),p.getString("address"),p.getString("maps"),p.getInt("palette"),
            if(p.isNull("rates")) null else readRates(p.getJSONArray("rates")),
            if(p.isNull("googleAccount")) null else p.getString("googleAccount"), if(p.isNull("googleColor")) null else p.getString("googleColor"),
            if(p.isNull("googleArgb")) null else p.getInt("googleArgb")).also(::validatePlace)
    }, (0 until rows.length()).map { n -> val e=rows.getJSONObject(n); val extras=e.getJSONArray("extras")
        ShiftEdit(e.getString("id"),e.getString("group"),e.getString("evidence"),e.getString("stableId"),
            LocalDateTime.parse(e.getString("start")),LocalDateTime.parse(e.getString("end")),Attendance.valueOf(e.getString("attendance")),
            (0 until extras.length()).map { i -> extras.getJSONObject(i).let { ExtraPeriod(LocalTime.parse(it.getString("start")),LocalTime.parse(it.getString("end"))) } },
            e.getString("note")).also(::validateEdit)
    }.also { require(it.map { e -> e.id }.distinct().size == it.size) })
}
fun validatePlace(p: PlacePreference) {
    require(p.name.length <= 80 && p.address.length <= 300 && p.mapsUrl.length <= 2048 && validMapsUrl(p.mapsUrl) && p.palette in 0..5)
    require((p.googleAccount == null) == (p.googleColor == null))
    if(p.googleColor!=null) require(p.googleColor.isNotBlank() && !p.googleAccount.isNullOrBlank() && p.googleArgb!=null)
    p.rates?.let { rates -> require(rates.isNotEmpty() && rates.map { it.date }.distinct().size==rates.size && rates.all { it.date>=RATE_BEGIN && it.cents in -1..999999 }) }
}
fun validateEdit(e: ShiftEdit) {
    require(e.id.isNotBlank() && e.group.isNotBlank() && e.stableId.isNotBlank() && e.originalEnd>e.originalStart)
    require(e.note.length <= 4000 && e.extras.size <= 10 && e.extras.all { it.start != it.end } && e.extraMinutes <= 1440)
}
