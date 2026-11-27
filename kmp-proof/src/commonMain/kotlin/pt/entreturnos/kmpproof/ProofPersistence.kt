package pt.entreturnos.kmpproof

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

data class ConfirmedProofRecord(
    val schemaVersion: Int = SCHEMA_VERSION,
    val fileName: String,
    val sourceId: String,
    val personKey: String,
    val canonicalName: String,
    val matchedNames: List<String>,
    val inspectedSheets: Int,
    val matchedRows: Int,
    val digest: String,
    val shifts: List<KmpShift>,
    val warnings: List<KmpParseWarning>,
) {
    val totalElapsedMinutes: Long get() = shifts.sumOf { it.elapsedMinutes }
    val totalWorkedMinutes: Long? get() = if (shifts.all { it.workedMinutes != null }) shifts.sumOf { it.workedMinutes!! } else null

    companion object {
        const val SCHEMA_VERSION = 1

        fun fromParseResult(
            fileName: String,
            config: KmpSourceConfig,
            result: KmpParseResult,
        ): ConfirmedProofRecord = ConfirmedProofRecord(
            schemaVersion = SCHEMA_VERSION,
            fileName = fileName,
            sourceId = config.sourceId,
            personKey = config.personKey,
            canonicalName = config.exactName,
            matchedNames = result.matchedNames,
            inspectedSheets = result.inspectedSheets,
            matchedRows = result.matchedRows,
            digest = canonicalDigest(result),
            shifts = result.shifts,
            warnings = result.warnings,
        )
    }
}

/**
 * Deterministic schema-v1 portable codec (no external serialization plugin required for KMP-01).
 * Uses a strictly versioned line-record format with checksum verification to reject truncated or corrupted files.
 */
object ProofRecordCodec {
    private const val HEADER = "ENTRETURNOS-KMP01-V1"

    fun encode(record: ConfirmedProofRecord): String {
        val body = buildList {
            add("meta|${record.schemaVersion}|${esc(record.fileName)}|${esc(record.sourceId)}|${esc(record.personKey)}|${esc(record.canonicalName)}|${record.inspectedSheets}|${record.matchedRows}|${esc(record.digest)}")
            add("names|${record.matchedNames.joinToString(",") { esc(it) }}")
            record.shifts.forEach { s ->
                val ev = s.sourceEvidence.joinToString(";") { e ->
                    "${e.sheet},${esc(e.cell)},${esc(e.header)},${esc(e.legend)},${e.timeBasis.name}"
                }
                add(
                    "shift|${esc(s.sourceId)}|${esc(s.personKey)}|${s.localDate}|${formatIsoDateTime(s.startLocalDateTime)}|" +
                        "${formatIsoDateTime(s.endLocalDateTime)}|${s.elapsedMinutes}|${s.unpaidBreakMinutes ?: ""}|" +
                        "${s.workedMinutes ?: ""}|${esc(s.confidence)}|${esc(s.stableId)}|$ev",
                )
            }
            record.warnings.forEach { w ->
                add(
                    "warn|${esc(w.sourceId)}|${w.sheet ?: ""}|${esc(w.cell ?: "")}|${esc(w.code)}|" +
                        "${esc(w.personKey ?: "")}|${w.month ?: ""}|${w.localDate ?: ""}",
                )
            }
        }.joinToString("\n")
        val checksum = sha256Hex(body)
        return "$HEADER|$checksum\n$body"
    }

    fun decode(raw: String): ConfirmedProofRecord? = runCatching {
        val nl = raw.indexOf('\n')
        if (nl < 0) return null
        val headerParts = raw.substring(0, nl).split('|')
        if (headerParts.size != 2 || headerParts[0] != HEADER) return null
        val body = raw.substring(nl + 1)
        if (sha256Hex(body) != headerParts[1]) return null

        val lines = body.split('\n').filter { it.isNotEmpty() }
        val meta = lines.firstOrNull()?.split('|') ?: return null
        if (meta.size != 9 || meta[0] != "meta") return null
        val schemaVersion = meta[1].toInt()
        if (schemaVersion != ConfirmedProofRecord.SCHEMA_VERSION) return null

        var matchedNames = emptyList<String>()
        val shifts = mutableListOf<KmpShift>()
        val warnings = mutableListOf<KmpParseWarning>()

        for (line in lines.drop(1)) {
            val parts = line.split('|')
            when (parts[0]) {
                "names" -> {
                    matchedNames = if (parts.size < 2 || parts[1].isEmpty()) emptyList()
                    else parts[1].split(',').map(::unesc)
                }
                "shift" -> {
                    require(parts.size == 12)
                    val evidence = if (parts[11].isEmpty()) emptyList() else parts[11].split(';').map { item ->
                        val ep = item.split(',')
                        require(ep.size == 5)
                        KmpEvidence(
                            sheet = ep[0].toInt(),
                            cell = unesc(ep[1]),
                            header = unesc(ep[2]),
                            legend = unesc(ep[3]),
                            timeBasis = KmpTimeBasis.valueOf(ep[4]),
                        )
                    }
                    shifts += KmpShift(
                        sourceId = unesc(parts[1]),
                        personKey = unesc(parts[2]),
                        localDate = LocalDate.parse(parts[3]),
                        startLocalDateTime = LocalDateTime.parse(parts[4]),
                        endLocalDateTime = LocalDateTime.parse(parts[5]),
                        elapsedMinutes = parts[6].toLong(),
                        unpaidBreakMinutes = parts[7].takeIf { it.isNotEmpty() }?.toInt(),
                        workedMinutes = parts[8].takeIf { it.isNotEmpty() }?.toLong(),
                        confidence = unesc(parts[9]),
                        sourceEvidence = evidence,
                        stableId = unesc(parts[10]),
                    )
                }
                "warn" -> {
                    require(parts.size == 8)
                    val ym = parts[6].takeIf { it.isNotEmpty() }?.let {
                        val ymParts = it.split('-')
                        KmpYearMonth(ymParts[0].toInt(), ymParts[1].toInt())
                    }
                    warnings += KmpParseWarning(
                        sourceId = unesc(parts[1]),
                        sheet = parts[2].takeIf { it.isNotEmpty() }?.toInt(),
                        cell = parts[3].takeIf { it.isNotEmpty() }?.let(::unesc),
                        code = unesc(parts[4]),
                        personKey = parts[5].takeIf { it.isNotEmpty() }?.let(::unesc),
                        month = ym,
                        localDate = parts[7].takeIf { it.isNotEmpty() }?.let(LocalDate::parse),
                    )
                }
            }
        }

        ConfirmedProofRecord(
            schemaVersion = schemaVersion,
            fileName = unesc(meta[2]),
            sourceId = unesc(meta[3]),
            personKey = unesc(meta[4]),
            canonicalName = unesc(meta[5]),
            matchedNames = matchedNames,
            inspectedSheets = meta[6].toInt(),
            matchedRows = meta[7].toInt(),
            digest = unesc(meta[8]),
            shifts = shifts,
            warnings = warnings,
        )
    }.getOrNull()

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                '%' -> sb.append("%25")
                '|' -> sb.append("%7C")
                ',' -> sb.append("%2C")
                ';' -> sb.append("%3B")
                '\n' -> sb.append("%0A")
                '\r' -> sb.append("%0D")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3)
                sb.append(hex.toInt(16).toChar())
                i += 3
            } else {
                sb.append(s[i])
                i++
            }
        }
        return sb.toString()
    }
}
