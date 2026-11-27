package pt.entreturnos.kmpproof

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KmpScheduleProofTest {
    private val parser = KmpScheduleParser()

    @Test
    fun syntheticPortugueseFixtureParsesAccentsAliasesOvernightMonthBoundaryAndLisbonDst() {
        val bytes = SyntheticKmpFixture.buildWorkbookBytes()
        val result = parser.parseBytes(bytes, SyntheticKmpFixture.defaultConfig)

        assertEquals(2, result.inspectedSheets)
        assertEquals(2, result.matchedRows)
        assertEquals(listOf("Inês São João", "Inês S. João"), result.matchedNames)
        assertEquals(6, result.shifts.size)

        // 1 & 2: Combined A/B on 15 Mar 2032
        assertEquals(LocalDate(2032, 3, 15), result.shifts[0].localDate)
        assertEquals(270L, result.shifts[0].elapsedMinutes)
        assertEquals(270L, result.shifts[0].workedMinutes)
        assertEquals(LocalDate(2032, 3, 15), result.shifts[1].localDate)
        assertEquals(270L, result.shifts[1].elapsedMinutes)
        assertEquals(15, result.shifts[1].unpaidBreakMinutes)
        assertEquals(255L, result.shifts[1].workedMinutes)

        // 3: Overnight across Europe/Lisbon Spring-Forward DST (27 Mar 23:00 -> 28 Mar 03:00 = 180 min)
        val springOvernight = result.shifts[2]
        assertEquals(LocalDate(2032, 3, 27), springOvernight.localDate)
        assertEquals(LocalDateTime(2032, 3, 28, 3, 0), springOvernight.endLocalDateTime)
        assertEquals(180L, springOvernight.elapsedMinutes)
        assertEquals(180L, springOvernight.workedMinutes)

        // 4: Month-boundary overnight (31 Mar 23:00 -> 01 Apr 03:00 = 240 min, anchored in March)
        val monthBoundary = result.shifts[3]
        assertEquals(LocalDate(2032, 3, 31), monthBoundary.localDate)
        assertEquals(LocalDateTime(2032, 4, 1, 3, 0), monthBoundary.endLocalDateTime)
        assertEquals(240L, monthBoundary.elapsedMinutes)

        // 5: Alias matched in NFD on Sheet 2 (01 Oct 2032)
        val octMorning = result.shifts[4]
        assertEquals(LocalDate(2032, 10, 1), octMorning.localDate)
        assertEquals(270L, octMorning.elapsedMinutes)

        // 6: Overnight across Europe/Lisbon Fall-Back DST (30 Oct 23:00 -> 31 Oct 03:00 = 300 min)
        val fallOvernight = result.shifts[5]
        assertEquals(LocalDate(2032, 10, 30), fallOvernight.localDate)
        assertEquals(LocalDateTime(2032, 10, 31, 3, 0), fallOvernight.endLocalDateTime)
        assertEquals(300L, fallOvernight.elapsedMinutes)

        // Totals & warnings (personal warnings only, colleague's Z never leaks)
        assertEquals(1530L, result.shifts.sumOf { it.elapsedMinutes })
        assertEquals(1515L, result.shifts.sumOf { it.workedMinutes!! })

        val warningSummary = result.warnings.map { Triple(it.code, it.cell, it.localDate) }
        assertEquals(
            listOf(
                Triple("UNKNOWN_OR_AMBIGUOUS_CODE", "Q4", LocalDate(2032, 3, 16)),
                Triple("AMBIGUOUS_LOCAL_TIME", "AC4", LocalDate(2032, 3, 28)),
                Triple("AMBIGUOUS_LOCAL_TIME", "AF4", LocalDate(2032, 10, 31)),
            ),
            warningSummary,
        )
        assertTrue(result.warnings.all { it.personKey == SyntheticKmpFixture.PERSON_KEY })
        assertEquals("2a3f01eb2e10", canonicalDigest(result))
    }

    @Test
    fun unicodeNfcNormalizationPreservesAccentsAndMatchesDecomposedForms() {
        assertEquals(normalizeName("Inês São João"), normalizeName("Ine\u0302s\u00a0Sa\u0303o Joa\u0303o"))
        assertNotEquals(normalizeName("Ines Sao Joao"), normalizeName("Inês São João"))
    }

    @Test
    fun persistenceCodecRoundTripsConfirmedScheduleAndRejectsCorruption() {
        val bytes = SyntheticKmpFixture.buildWorkbookBytes()
        val parsed = parser.parseBytes(bytes, SyntheticKmpFixture.defaultConfig)
        val record = ConfirmedProofRecord.fromParseResult(
            fileName = SyntheticKmpFixture.FILE_NAME,
            config = SyntheticKmpFixture.defaultConfig,
            result = parsed,
        )

        val encoded = ProofRecordCodec.encode(record)
        val decoded = ProofRecordCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(record, decoded)
        assertEquals(12, decoded.digest.length)

        // Tampered payload fails checksum check
        val tampered = encoded.replace("Inês São João", "Outro Nome")
        assertNull(ProofRecordCodec.decode(tampered))
    }

    @Test
    fun malformedAndUnsafeXlsxInputsFailClosed() {
        val corrupt = parser.parseBytes("not a zip".encodeToByteArray(), SyntheticKmpFixture.defaultConfig)
        assertTrue(corrupt.shifts.isEmpty())
        assertEquals(listOf("UNREADABLE_XLSX"), corrupt.warnings.map { it.code })

        val dtdZip = writeStoredZip(
            listOf(
                "xl/workbook.xml" to """<!DOCTYPE workbook [<!ENTITY secret SYSTEM "file:///etc/passwd">]><workbook>&secret;</workbook>""".encodeToByteArray(),
            ),
        )
        val dtdResult = parser.parseBytes(dtdZip, SyntheticKmpFixture.defaultConfig)
        assertTrue(dtdResult.shifts.isEmpty())
        assertEquals(listOf("UNREADABLE_XLSX"), dtdResult.warnings.map { it.code })

        val badEncodingZip = writeStoredZip(
            listOf(
                "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-16"?><workbook/>""".encodeToByteArray(),
            ),
        )
        val encodingResult = parser.parseBytes(badEncodingZip, SyntheticKmpFixture.defaultConfig)
        assertTrue(encodingResult.shifts.isEmpty())
        assertEquals(listOf("UNREADABLE_XLSX"), encodingResult.warnings.map { it.code })
    }
}
