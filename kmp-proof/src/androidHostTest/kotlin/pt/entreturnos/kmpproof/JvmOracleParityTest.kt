package pt.entreturnos.kmpproof

import escala.ScheduleParser
import escala.SourceConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Oracle parity suite: proves that KmpScheduleParser matches the production JVM :parser
 * bit-for-bit on shifts, stableIds, Lisbon DST minutes, evidence, and warnings for
 * STORED, DEFLATE, and the tracked binary fixture bundled in Android and iOS hosts.
 */
class JvmOracleParityTest {
    private val jvmOracle = ScheduleParser()
    private val kmpParser = KmpScheduleParser()

    private fun buildDeflatedXlsxBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in SyntheticKmpFixture.buildXlsxParts()) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun assertParity(xlsxBytes: ByteArray, exactName: String) {
        val tempFile = Files.createTempFile("kmp01-oracle-", ".xlsx")
        try {
            Files.write(tempFile, xlsxBytes)
            val jvmConfig = SourceConfig(
                sourceId = SyntheticKmpFixture.SOURCE_ID,
                personKey = SyntheticKmpFixture.PERSON_KEY,
                exactName = exactName,
                allowCombinedCodes = true,
                unpaidBreakByCode = mapOf("A" to 0, "B" to 15, "N" to 0, "G" to 0),
            )
            val kmpConfig = KmpSourceConfig(
                sourceId = SyntheticKmpFixture.SOURCE_ID,
                personKey = SyntheticKmpFixture.PERSON_KEY,
                exactName = exactName,
                aliases = emptyList(),
                allowCombinedCodes = true,
                unpaidBreakByCode = mapOf("A" to 0, "B" to 15, "N" to 0, "G" to 0),
            )

            val oracleResult = jvmOracle.parse(tempFile, jvmConfig)
            val kmpResult = kmpParser.parseBytes(xlsxBytes, kmpConfig)

            assertEquals("inspectedSheets", oracleResult.inspectedSheets, kmpResult.inspectedSheets)
            assertEquals("matchedRows", oracleResult.matchedRows, kmpResult.matchedRows)
            assertEquals("shift count", oracleResult.shifts.size, kmpResult.shifts.size)

            oracleResult.shifts.zip(kmpResult.shifts).forEachIndexed { idx, (o, k) ->
                assertEquals("shift[$idx].sourceId", o.sourceId, k.sourceId)
                assertEquals("shift[$idx].personKey", o.personKey, k.personKey)
                assertEquals("shift[$idx].localDate", o.localDate.toString(), k.localDate.toString())
                assertEquals("shift[$idx].startLocalDateTime", o.startLocalDateTime.toString(), formatIsoDateTime(k.startLocalDateTime))
                assertEquals("shift[$idx].endLocalDateTime", o.endLocalDateTime.toString(), formatIsoDateTime(k.endLocalDateTime))
                assertEquals("shift[$idx].elapsedMinutes", o.elapsedMinutes, k.elapsedMinutes)
                assertEquals("shift[$idx].unpaidBreakMinutes", o.unpaidBreakMinutes, k.unpaidBreakMinutes)
                assertEquals("shift[$idx].workedMinutes", o.workedMinutes, k.workedMinutes)
                assertEquals("shift[$idx].confidence", o.confidence, k.confidence)
                assertEquals("shift[$idx].stableId", o.stableId, k.stableId)
                assertEquals(
                    "shift[$idx].evidence",
                    o.sourceEvidence.map { listOf(it.sheet, it.cell, it.header, it.legend, it.timeBasis.name) },
                    k.sourceEvidence.map { listOf(it.sheet, it.cell, it.header, it.legend, it.timeBasis.name) },
                )
            }

            assertEquals(
                "warnings",
                oracleResult.warnings.map {
                    listOf(it.sourceId, it.sheet, it.cell, it.code, it.personKey, it.month?.toString(), it.localDate?.toString())
                },
                kmpResult.warnings.map {
                    listOf(it.sourceId, it.sheet, it.cell, it.code, it.personKey, it.month?.toString(), it.localDate?.toString())
                },
            )
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    @Test
    fun primaryNameAndAliasEachMatchProductionJvmOracleOnStoredDeflatedAndBundledFixtures() {
        val storedBytes = SyntheticKmpFixture.buildWorkbookBytes()
        val deflatedBytes = buildDeflatedXlsxBytes()

        val repoRoot = Path.of("..").toAbsolutePath().normalize()
        val canonicalFixture = repoRoot.resolve("kmp-proof/fixtures/${SyntheticKmpFixture.FILE_NAME}")
        val androidAsset = repoRoot.resolve("proof-android/src/main/assets/${SyntheticKmpFixture.FILE_NAME}")
        val iosResource = repoRoot.resolve("iosApp/EntreTurnosProof/${SyntheticKmpFixture.FILE_NAME}")
        assertTrue("Missing tracked fixture $canonicalFixture", Files.isRegularFile(canonicalFixture))
        val trackedBytes = Files.readAllBytes(canonicalFixture)
        assertArrayEquals("Android asset differs from canonical fixture", trackedBytes, Files.readAllBytes(androidAsset))
        assertArrayEquals("iOS resource differs from canonical fixture", trackedBytes, Files.readAllBytes(iosResource))

        for (candidate in listOf(storedBytes, deflatedBytes, trackedBytes)) {
            assertParity(candidate, SyntheticKmpFixture.CANONICAL_NAME)
            assertParity(candidate, SyntheticKmpFixture.ALIAS_NAME)
        }

        val storedCombined = kmpParser.parseBytes(storedBytes, SyntheticKmpFixture.defaultConfig)
        val deflatedCombined = kmpParser.parseBytes(deflatedBytes, SyntheticKmpFixture.defaultConfig)
        val trackedCombined = kmpParser.parseBytes(trackedBytes, SyntheticKmpFixture.defaultConfig)

        val digest = canonicalDigest(trackedCombined)
        assertEquals(digest, canonicalDigest(storedCombined))
        assertEquals(digest, canonicalDigest(deflatedCombined))
        assertEquals(6, trackedCombined.shifts.size)
        assertEquals(3, trackedCombined.warnings.size)
        assertTrue(trackedCombined.shifts.all { it.stableId.length == 64 })
    }

    @Test
    fun syntheticLouresXlsbMatchesProductionJvmOracleBitForBit() {
        val xlsbBytes = SyntheticXlsbFixture.buildLouresSyntheticXlsbBytes()
        val tempFile = Files.createTempFile("imp01-loures-oracle-", ".xlsb")
        try {
            Files.write(tempFile, xlsbBytes)
            val preset = escala.PresetRegistry.find(escala.PresetRegistry.PRECISE_ULS_LOURES)!!
            val jvmResult = jvmOracle.parse(tempFile, preset.toSourceConfig("source-3", "person-ana", "Ana Exemplo"))
            val kmpResult = kmpParser.parseBytes(xlsbBytes, SyntheticXlsbFixture.louresKmpConfig)

            assertEquals("inspectedSheets", jvmResult.inspectedSheets, kmpResult.inspectedSheets)
            assertEquals("matchedRows", jvmResult.matchedRows, kmpResult.matchedRows)
            assertEquals("shift count", jvmResult.shifts.size, kmpResult.shifts.size)
            jvmResult.shifts.zip(kmpResult.shifts).forEachIndexed { idx, (o, k) ->
                assertEquals("shift[$idx].stableId", o.stableId, k.stableId)
                assertEquals("shift[$idx].workedMinutes", o.workedMinutes, k.workedMinutes)
                assertEquals("shift[$idx].subUnit", o.sourceEvidence.single().subUnit, k.sourceEvidence.single().subUnit)
                assertEquals("shift[$idx].timeBasis", o.sourceEvidence.single().timeBasis.name, k.sourceEvidence.single().timeBasis.name)
            }
            assertEquals(
                jvmResult.warnings.map { listOf(it.code, it.cell, it.personKey) },
                kmpResult.warnings.map { listOf(it.code, it.cell, it.personKey) },
            )
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }
}
