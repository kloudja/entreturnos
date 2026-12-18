package pt.escala.offline

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import escala.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.security.cert.Certificate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
class MultiPlaceImportTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private suspend fun cleanWorkplacePreferences(): Preferences {
        val prefs = Preferences(context)
        prefs.demo(DemoScenario.STANDARD)
        prefs.flow.first().placeSlots().filter { it >= 3 }.forEach { prefs.removePlace(it) }
        for (slot in 1..2) prefs.saveWorkplace(slot, PlacePreference(palette = slot - 1), "")
        return prefs
    }

    @Test fun sharePointHtmlErrorsAreClassifiedWithoutWritingTheBody() = runBlocking {
        val cases = listOf(
            "<html>THIS LINK HAS BEEN REMOVED</html>" to "linkRemoved",
            "<html>access to this document has been removed<form>Sign in</form></html>" to "linkRemoved",
            "<html>login.microsoftonline</html>" to "signin",
            "<html><form>Sign in</form></html>" to "signin",
            "<html><input type=\"password\"></html>" to "signin",
            "<html>Unexpected synthetic page</html>" to "html",
            "" to "invalid",
        )
        val target = File(context.cacheDir, "synthetic-html-response")
        for ((html, reason) in cases) {
            val downloader = HttpsOfficialDownloader(open = { url: URL ->
                object : HttpsURLConnection(url) {
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                    override fun getCipherSuite() = "synthetic"
                    override fun getLocalCertificates(): Array<Certificate>? = null
                    override fun getServerCertificates(): Array<Certificate> = emptyArray()
                    override fun getResponseCode() = 200
                    override fun getContentType() = "TEXT/HTML; charset=utf-8"
                    override fun getInputStream() = html.byteInputStream()
                }
            })
            val failure = runCatching { downloader.fetch("https://example.sharepoint.com/synthetic", target, null) }.exceptionOrNull()
            assertEquals(reason, (failure as? FetchFailure)?.reason)
            assertFalse(target.exists())
        }
        assertEquals(
            "O SharePoint indica que este link foi removido ou deixou de estar partilhado. Peça um novo link «Qualquer pessoa com a ligação pode ver» e substitua-o nas definições do local.",
            fetchMessage("linkRemoved", false),
        )
        assertEquals(
            "O link abre uma página do SharePoint em vez do ficheiro (pode exigir início de sessão). No browser pode funcionar porque tem sessão iniciada. Use um link «Qualquer pessoa com a ligação».",
            fetchMessage("signin", false),
        )
        assertEquals(fetchMessage("signin", false), fetchMessage("html", false))
    }

    @Test fun noticesCollapsePauseWarningsAndShowUncachedErrorsOutsideTheSelectedMonth() {
        val month = YearMonth.of(2032, 5)
        val pauseCodes = listOf("BREAK_UNCONFIRMED", "BREAK_POLICY_CONFLICT", "INVALID_BREAK")
        val warnings = pauseCodes.mapIndexed { index, code ->
            ParseWarning("source-1", 1, null, code, APP_PERSON_KEY, month, month.atDay(index + 1))
        } + ParseWarning("source-1", null, null, "PERSON_NOT_FOUND_IN_SOURCE", APP_PERSON_KEY, month)
        val snapshot = Snapshot(listOf(
            SourceData("source-1", ParseResult(emptyList(), warnings, 1, 1), cachedAt = 1),
            SourceData("source-2", ParseResult(emptyList(), emptyList(), 0, 0), cachedAt = 0, fetchError = "linkRemoved"),
        ))
        val placeName: (String) -> String = { "Local fictício ${sourceSlot(it)}" }
        val firstPlace = personalNotices(snapshot, month, "source-1", placeName)
        assertEquals(2, firstPlace.size)
        val pause = firstPlace.single { it.message.contains("Pausa") }
        assertNull(pause.date)
        assertTrue(pause.message.contains("Definições › Local fictício 1 › Pausa"))
        assertTrue(pause.message.contains("«Sem pausa»"))
        assertTrue(firstPlace.any { it.message.contains("escolha o seu nome da lista") })
        for (selectedMonth in listOf(month, month.plusMonths(1))) {
            val uncached = personalNotices(snapshot, selectedMonth, "source-2", placeName).single()
            assertEquals("Local fictício 2: ${fetchMessage("linkRemoved", false)}", uncached.message)
            assertNull(uncached.date)
        }
    }

    @Test fun nameSuggestionsUseTokensAndLeaveTheSelectionToTheUser() {
        val labels = listOf("Á B C", "A C", "A D C", "A B D C", "B C D", "Á D C", "A E C", "A F C", "A G C", "a b c")
        assertEquals(labels.take(4) + "A E C", suggestNames("A B C", labels))
        assertEquals(listOf("Pessoa Éxemplo"), suggestNames("exemplo", listOf("Pessoa Éxemplo", "Modelo Outra")))
        assertTrue(suggestNames(" ., ", labels).isEmpty())
    }

    @Test fun personalCodecPreservesNullZeroAndPositivePausesAndReadsBothLegacySchemas() {
        val state = PersonalState(places = mapOf(
            1 to PlacePreference(unpaidBreakMinutes = null),
            2 to PlacePreference(unpaidBreakMinutes = 0),
            3 to PlacePreference(unpaidBreakMinutes = 30),
        ))
        val encoded = encodePersonal(state)
        assertEquals(state, decodePersonal(encoded, 1600, 1600))
        val legacy = JSONObject(encoded)
        val places = legacy.getJSONObject("places")
        places.getJSONObject("2").remove("unpaidBreak")
        assertNull(decodePersonal(legacy.toString(), 1600, 1600).places.getValue(2).unpaidBreakMinutes)
        legacy.put("schema", 1)
        assertNull(decodePersonal(legacy.toString(), 1600, 1600).places.getValue(2).unpaidBreakMinutes)
        assertThrows(IllegalArgumentException::class.java) { validatePlace(PlacePreference(unpaidBreakMinutes = 241)) }
    }

    @Test fun workplaceEditsPreserveOtherSlotsAndReparseTheCacheWithTheNewPause() = runBlocking {
        val repository = LocalRepository(context, OfficialDownloader { url, destination, _ ->
            context.assets.open("demo-1.xlsx").use { input -> destination.outputStream().use { input.copyTo(it) } }
            Download(false, Validators(url))
        })
        val inputs = PersonalInputs(context)
        val prefs = cleanWorkplacePreferences()
        val person = "Pessoa Exemplo"
        val original = WorkplaceDraft("https://example.sharepoint.com/synthetic-1", person, PlacePreference())
        suspend fun save(slot: Int, draft: WorkplaceDraft) {
            repository.saveWorkplaceSlot(slot, draft)
            prefs.saveWorkplace(slot, draft.preference, draft.exactName)
        }
        for (slot in 1..3) {
            assertEquals(slot, nextWorkplaceSlot(prefs.flow.first(), repository.sourceLinks()))
            save(slot, original.copy(link = "https://example.sharepoint.com/synthetic-$slot"))
        }
        val first = inputs.source(1).toString()
        val third = inputs.source(3).toString()
        val secondScope = inputs.source(2)!!.getString("cacheScope")
        repository.refresh(prefs.flow.first())
        val before = repository.load(prefs.flow.first()).sources.single { it.id == "source-2" }
        assertTrue(before.result.shifts.isNotEmpty())
        assertTrue(before.result.shifts.all { it.workedMinutes == null })
        assertTrue(person in repository.personLabels(2))
        val second = original.copy(link = "https://example.sharepoint.com/synthetic-2")
        save(2, second.copy(preference = PlacePreference(name = " Local fictício ", unpaidBreakMinutes = 30)))
        assertEquals(secondScope, inputs.source(2)!!.getString("cacheScope"))
        assertEquals("Local fictício", prefs.flow.first().placeName("source-2"))
        val after = repository.load(prefs.flow.first()).sources.single { it.id == "source-2" }
        assertEquals(before.cachedAt, after.cachedAt)
        assertEquals(before.result.shifts.map { it.elapsedMinutes - 30 }, after.result.shifts.map { it.workedMinutes })
        save(2, second.copy(link = "https://example.sharepoint.com/synthetic-replacement"))
        assertNotEquals(secondScope, inputs.source(2)!!.getString("cacheScope"))
        assertEquals(first, inputs.source(1).toString())
        assertEquals(third, inputs.source(3).toString())
        assertTrue(repository.personLabels(2).isEmpty())

        repository.clearWorkplaceSlot(3)
        prefs.removePlace(3)
        assertNull(inputs.source(3))
        assertFalse(3 in prefs.flow.first().placeSlots())
        assertEquals(first, inputs.source(1).toString())
        val remainingLinks = repository.sourceLinks()
        assertTrue(remainingLinks[1].endsWith("synthetic-replacement"))
        assertEquals("", remainingLinks[2])
        assertEquals(4, nextWorkplaceSlot(prefs.flow.first(), remainingLinks))
        assertTrue(repository.load(prefs.flow.first()).sources.none { it.id == "source-3" })
        save(2, second.copy(link = "", exactName = ""))
        assertNull(inputs.source(2))
        assertEquals("", prefs.flow.first().nameForSlot(2))
    }

    @Test fun changingToLouresPresetEnablesCombinedShiftsForEitherLink() = runBlocking {
        val name = "Pessoa Sintética"
        val link = "https://example.sharepoint.com/synthetic-loures"
        val workbook = syntheticLouresXlsb(name)
        val repository = LocalRepository(context, OfficialDownloader { url, destination, _ ->
            destination.writeBytes(workbook)
            Download(false, Validators(url))
        })
        val inputs = PersonalInputs(context)
        val settings = Settings(name1 = name, month = YearMonth.of(2032, 5))
        inputs.save(listOf(ScheduleSourceInput(link, name)))
        val legacyConfig = repository.backupConfig()
        for (newLink in listOf(link, "$link-replacement")) {
            repository.restoreConfig(legacyConfig)
            val legacy = inputs.source(1)!!
            assertFalse(legacy.getBoolean("combined"))
            assertFalse(legacy.has("presetId"))
            val draft = WorkplaceDraft(newLink, name, PlacePreference(presetId = PresetRegistry.PRECISE_ULS_LOURES))
            repository.saveWorkplaceSlot(1, draft)

            assertTrue(inputs.source(1)!!.getBoolean("combined"))
            repository.refresh(settings)
            val shifts = repository.load(settings).sources.single().result.shifts
            assertEquals(listOf(300L, 180L), shifts.map { it.workedMinutes })
        }
    }

    @Test fun workplaceAllocationPreservesSettingsAndReusesGapsOnlyAtCapacity() {
        val settings = Settings(personal = PersonalState(places = mapOf(
            1 to PlacePreference(address = "Rua Fictícia"),
            2 to PlacePreference(unpaidBreakMinutes = 0),
        )))
        assertEquals(4, nextWorkplaceSlot(settings, List(3) { "" }))
        assertEquals(3, nextWorkplaceSlot(settings, List(MAX_WORKPLACES) { "" }))
    }

    @Test fun sourceConfigCanBeRestoredAfterAnUpdateOrFirstSave() = runBlocking {
        val repository = LocalRepository(context)
        val draft = WorkplaceDraft("https://example.sharepoint.com/synthetic", "Pessoa Exemplo", PlacePreference())
        val absent = repository.backupConfig()
        assertNull(absent)
        repository.saveWorkplaceSlot(3, draft)
        val saved = repository.backupConfig()
        assertNotNull(saved)
        repository.clearWorkplaceSlot(3)

        repository.restoreConfig(saved)
        assertEquals(draft.link, repository.sourceLinks()[2])
        repository.restoreConfig(absent)
        assertNull(repository.backupConfig())
        assertEquals(2, repository.configuredSlotCount())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun savingTheFirstWorkplaceImmediatelyDownloadsItsSchedule() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val store = ViewModelStore()
        Dispatchers.setMain(main)
        try {
            val prefs = cleanWorkplacePreferences()
            val repository = LocalRepository(context, OfficialDownloader { url, destination, _ ->
                context.assets.open("demo-1.xlsx").use { input -> destination.outputStream().use { input.copyTo(it) } }
                Download(false, Validators(url))
            })
            val provider = ViewModelProvider(store, object : ViewModelProvider.Factory {
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    @Suppress("UNCHECKED_CAST")
                    return ScheduleViewModel(context, repository, prefs) as T
                }
            })
            val vm = withContext(main) { provider[ScheduleViewModel::class.java] }
            withTimeout(15_000) { vm.state.first { it.needsSources && !it.loading } }
            val link = "https://example.sharepoint.com/first-synthetic-workplace"
            val draft = WorkplaceDraft(link, "Pessoa Exemplo", PlacePreference(unpaidBreakMinutes = 30))
            withContext(main) { vm.saveWorkplace(null, draft) }
            val ready = withTimeout(15_000) {
                vm.state.first { !it.loading && !it.refreshing && it.snapshot?.sources?.singleOrNull()?.confirmedAt != null }
            }
            assertEquals(1, ready.sourcesSaved)
            assertEquals(listOf(link, ""), ready.sourceLinks)
            assertEquals("Pessoa Exemplo", ready.settings.nameForSlot(1))
            val shifts = requireNotNull(ready.snapshot).shifts
            assertTrue(shifts.isNotEmpty())
            assertTrue(shifts.all { it.workedMinutes == it.elapsedMinutes - 30 })
        } finally {
            withContext(main) { store.clear() }
            Dispatchers.resetMain()
            main.close()
        }
    }

    /** Minimal synthetic .xlsb builder for Android LocalRepository multi-source tests (100% synthetic data). */
    private fun syntheticLouresXlsb(personName: String): ByteArray {
        fun putRec(out: ByteArrayOutputStream, id: Int, payload: ByteArray) {
            if (id < 0x80) out.write(id) else { out.write((id and 0x7F) or 0x80); out.write((id ushr 7) and 0x7F) }
            var len = payload.size
            while (true) {
                var b = len and 0x7F; len = len ushr 7; if (len != 0) b = b or 0x80; out.write(b); if (len == 0) break
            }
            out.write(payload)
        }
        fun leInt(vararg xs: Int): ByteArray = ByteBuffer.allocate(xs.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { xs.forEach { putInt(it) } }.array()
        fun wstr(s: String): ByteArray {
            val u = s.toByteArray(Charsets.UTF_16LE)
            return ByteBuffer.allocate(4 + u.size).order(ByteOrder.LITTLE_ENDIAN).putInt(s.length).put(u).array()
        }
        val strings = listOf("UCSP Norte", "Enfermeiros", personName, "M/T", "FE", "UCSP Sul", "T", "Nota 16h15", "Colega Outro")
        val wb = ByteArrayOutputStream().apply {
            putRec(this, 0x0099, leInt(0))
            val sh = ByteArrayOutputStream().apply { write(leInt(0, 1)); write(wstr("rId1")); write(wstr("Maio 2032")) }.toByteArray()
            putRec(this, 0x009C, sh)
        }
        val sst = ByteArrayOutputStream().apply {
            strings.forEach { s -> putRec(this, 0x0013, ByteArrayOutputStream().apply { write(0); write(wstr(s)) }.toByteArray()) }
        }
        val styles = ByteArrayOutputStream().apply {
            putRec(this, 0x0269, leInt(1)); putRec(this, 0x002F, byteArrayOf(0, 0, 0, 0)); putRec(this, 0x026A, ByteArray(0))
        }
        val ws = ByteArrayOutputStream().apply {
            // Row 2: A2 = UCSP Norte
            putRec(this, 0x0000, leInt(1)); putRec(this, 0x0007, leInt(0, 0, 0))
            // Row 3: A3 = Enfermeiros, B3..AF3 = 1..31
            putRec(this, 0x0000, leInt(2)); putRec(this, 0x0007, leInt(0, 0, 1))
            for (d in 1..31) {
                val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(d).putInt(0).putDouble(d.toDouble()).array()
                putRec(this, 0x0005, b)
            }
            // Row 4: A4 = personName, H4 (day 7, Fri) = M/T, K4 (day 10, Mon) = FE
            putRec(this, 0x0000, leInt(3))
            putRec(this, 0x0007, leInt(0, 0, 2))
            putRec(this, 0x0007, leInt(7, 0, 3))
            putRec(this, 0x0007, leInt(10, 0, 4))
            // Row 5: colleague row with side-column clock note (col AM = 38) -> must not quarantine row 4
            putRec(this, 0x0000, leInt(4))
            putRec(this, 0x0007, leInt(0, 0, 8))
            putRec(this, 0x0007, leInt(38, 0, 7))
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(n: String, b: ByteArray) { zip.putNextEntry(ZipEntry(n)); zip.write(b); zip.closeEntry() }
            add("[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"bin\" ContentType=\"application/vnd.ms-excel.sheet.binary.macroEnabled.main\"/><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/></Types>".toByteArray())
            add("xl/workbook.bin", wb.toByteArray())
            add("xl/_rels/workbook.bin.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.bin\"/></Relationships>".toByteArray())
            add("xl/sharedStrings.bin", sst.toByteArray())
            add("xl/styles.bin", styles.toByteArray())
            add("xl/worksheets/sheet1.bin", ws.toByteArray())
        }
        return out.toByteArray()
    }

    @Test
    fun legacySchema1MigratesLosslesslyAndSupportsThreePlusPlacesWithPreservedShiftGroups() {
        val s1 = testShift(source = "source-1")
        val s2 = testShift(source = "source-2", start = "14:00", end = "18:00")
        val legacySettings = Settings("Pessoa Exemplo", "Pessoa Exemplo", YearMonth.of(2032, 5))
        val edit1 = ShiftEdit("e1", shiftGroup(s1, legacySettings), shiftEvidence(s1), s1.stableId, s1.startLocalDateTime, s1.endLocalDateTime, Attendance.MISSED, emptyList(), "Nota Alhandra")
        val edit2 = ShiftEdit("e2", shiftGroup(s2, legacySettings), shiftEvidence(s2), s2.stableId, s2.startLocalDateTime, s2.endLocalDateTime, Attendance.DONE, listOf(ExtraPeriod(LocalTime.of(18, 0), LocalTime.of(19, 0))), "Nota Forte")

        val schema1Json = """
            {
              "schema": 1,
              "global": [{"date": "1900-01-01", "cents": 1600}],
              "places": {
                "1": {"enabled": true, "name": "Alhandra", "address": "Rua 1", "maps": "", "palette": 0, "rates": null, "googleAccount": null, "googleColor": null, "googleArgb": null},
                "2": {"enabled": true, "name": "Forte da Casa", "address": "Rua 2", "maps": "", "palette": 1, "rates": [{"date": "1900-01-01", "cents": 1800}], "googleAccount": null, "googleColor": null, "googleArgb": null}
              },
              "edits": [
                {"id": "e1", "group": "${edit1.group}", "evidence": "${edit1.evidence}", "stableId": "${edit1.stableId}", "start": "${edit1.originalStart}", "end": "${edit1.originalEnd}", "attendance": "MISSED", "note": "Nota Alhandra", "extras": []},
                {"id": "e2", "group": "${edit2.group}", "evidence": "${edit2.evidence}", "stableId": "${edit2.stableId}", "start": "${edit2.originalStart}", "end": "${edit2.originalEnd}", "attendance": "DONE", "note": "Nota Forte", "extras": [{"start": "18:00", "end": "19:00"}]}
              ]
            }
        """.trimIndent()

        val migrated = decodePersonal(schema1Json, 1600, 1600)
        assertEquals(2, migrated.places.size)
        assertEquals(OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS, migrated.place("source-1").calendarPolicy)
        assertEquals(1800L, migrated.rate("source-2", LocalDate.of(2032, 5, 7)))

        // Expand to 4 workplaces: slot 3 (ULS Loures) and slot 4 (IPO Lisboa Internamento 24/7)
        val s3 = testShift(source = "source-3", start = "08:00", end = "13:00")
        val expandedPlaces = migrated.places + mapOf(
            3 to PlacePreference(name = "ULS Loures", palette = 2, exactName = "Ana Loures", presetId = PresetRegistry.PRECISE_ULS_LOURES, calendarPolicy = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS),
            4 to PlacePreference(name = "IPO Lisboa · Internamento", palette = 3, exactName = "ANA IPO", presetId = PresetRegistry.IPO_LISBOA_INTERNAMENTO, calendarPolicy = OperatingCalendarPolicy.CONTINUOUS_24_7),
        )
        val expandedSettings = legacySettings.copy(personal = migrated.copy(places = expandedPlaces), namesBySlot = mapOf(3 to "Ana Loures", 4 to "ANA IPO"))
        val edit3 = ShiftEdit("e3", shiftGroup(s3, expandedSettings), shiftEvidence(s3), s3.stableId, s3.startLocalDateTime, s3.endLocalDateTime, Attendance.DONE, emptyList(), "Nota Loures")
        val stateWith4 = migrated.copy(places = expandedPlaces, edits = listOf(edit1, edit2, edit3))

        val roundTripped = decodePersonal(encodePersonal(stateWith4), 1600, 1600)
        assertEquals(stateWith4, roundTripped)
        val finalSettings = expandedSettings.copy(personal = roundTripped)
        assertEquals(listOf(1, 2, 3, 4), finalSettings.placeSlots())
        assertEquals("source-1", editSource(edit1, finalSettings))
        assertEquals("source-2", editSource(edit2, finalSettings))
        assertEquals("source-3", editSource(edit3, finalSettings))
        assertEquals("Nota Alhandra", resolveEdit(s1, finalSettings, listOf(s1, s2, s3)).edit?.note)
        assertEquals("Nota Loures", resolveEdit(s3, finalSettings, listOf(s1, s2, s3)).edit?.note)
    }

    @Test
    fun perWorkplaceCalendarPolicyKeepsWeekendsAndHolidaysFor24_7WithoutAffectingWeekdayPlaces() {
        val saturday = LocalDate.of(2032, 5, 8) // Saturday
        val holiday = LocalDate.of(2032, 5, 27) // Corpo de Deus 2032 (national holiday)
        val weekday = LocalDate.of(2032, 5, 7)  // Friday

        val alhandraWeekday = testShift(weekday, "08:15", "12:45", source = "source-1").let { it.copy(unpaidBreakMinutes = 0, workedMinutes = it.elapsedMinutes) }
        val alhandraSaturday = testShift(saturday, "08:15", "12:45", source = "source-1").let { it.copy(unpaidBreakMinutes = 0, workedMinutes = it.elapsedMinutes) }
        val ipoSaturday = testShift(saturday, "08:00", "16:00", source = "source-4").let { it.copy(unpaidBreakMinutes = 0, workedMinutes = it.elapsedMinutes) }
        val ipoHolidayNight = testShift(holiday, "22:30", "08:30", source = "source-4").let { it.copy(unpaidBreakMinutes = 0, workedMinutes = it.elapsedMinutes) }

        val personal = PersonalState(
            places = mapOf(
                1 to PlacePreference(name = "Alhandra", palette = 0, calendarPolicy = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS),
                2 to PlacePreference(name = "Forte da Casa", palette = 1, calendarPolicy = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS),
                4 to PlacePreference(name = "IPO Lisboa · Internamento", palette = 3, calendarPolicy = OperatingCalendarPolicy.CONTINUOUS_24_7),
            ),
        )
        val settings = Settings("Pessoa Exemplo", "Pessoa Exemplo", YearMonth.of(2032, 5), personal = personal, namesBySlot = mapOf(4 to "Pessoa Exemplo"))
        val snapshot = Snapshot(
            listOf(
                SourceData("source-1", ParseResult(listOf(alhandraWeekday, alhandraSaturday), emptyList(), 1, 1), 1L),
                SourceData("source-4", ParseResult(listOf(ipoSaturday, ipoHolidayNight), emptyList(), 1, 1), 1L),
            ),
        )
        val screen = ScreenState(loading = false, settings = settings, snapshot = snapshot)

        val visible = sourceShifts(screen)
        // Alhandra Saturday is filtered out (legacy closure preserved), while IPO Saturday + Holiday Night are KEPT!
        assertEquals(listOf(alhandraWeekday, ipoSaturday, ipoHolidayNight).map { it.stableId }.toSet(), visible.map { it.stableId }.toSet())

        // Available days for Alhandra alone = 20 business days; for IPO alone = 31 calendar days
        val alhandraTotals = workTotals(screen, YearMonth.of(2032, 5), Instant.parse("2032-06-01T00:00:00Z"), source = "source-1")
        assertEquals(20, alhandraTotals.availableDays)
        assertEquals(BigDecimal("72.00"), alhandraTotals.forecast)

        val ipoTotals = workTotals(screen, YearMonth.of(2032, 5), Instant.parse("2032-06-01T00:00:00Z"), source = "source-4")
        assertEquals(31, ipoTotals.availableDays)
        assertEquals(1080L, ipoTotals.minutes) // 480 + 600
    }

    @Test
    fun repositoryDownloadsAndParsesThirdLouresXlsbSourceAlongsideAlhandraAndForte() = runBlocking {
        val baseUrl = "https://example.sharepoint.com/shared?site="
        val demo1 = context.assets.open("demo-1.xlsx").use { it.readBytes() }
        val demo2 = context.assets.open("demo-2.xlsx").use { it.readBytes() }
        val louresXlsb = syntheticLouresXlsb("Ana Loures")

        val repo = LocalRepository(
            context,
            OfficialDownloader { address, dest, _ ->
                val payload = when {
                    address.endsWith("1") -> demo1
                    address.endsWith("2") -> demo2
                    else -> louresXlsb
                }
                dest.writeBytes(payload)
                Download(false, Validators(address, "etag-1"))
            },
        )
        val inputs = listOf(
            ScheduleSourceInput("${baseUrl}1", "Pessoa Exemplo", "Alhandra", PresetRegistry.PRECISE_ALHANDRA),
            ScheduleSourceInput("${baseUrl}2", "Pessoa Exemplo", "Forte da Casa", PresetRegistry.PRECISE_FORTE_DA_CASA),
            ScheduleSourceInput("${baseUrl}3", "Ana Loures", "ULS Loures", PresetRegistry.PRECISE_ULS_LOURES),
        )
        assertTrue(validScheduleSources(inputs))
        repo.configureSources(inputs)
        val prefs = Preferences(context)
        try {
            prefs.syncConfiguredSources(inputs)
            val settings = prefs.flow.first().copy(month = YearMonth.of(2032, 5))

            repo.refresh(settings)
            val snapshot = repo.load(settings)

            assertEquals(listOf("source-1", "source-2", "source-3"), snapshot.sources.map { it.id })
            assertTrue(snapshot.sources.all { it.fetchError == null && it.confirmedAt != null })
            val louresShifts = snapshot.sources[2].result.shifts
            assertEquals(2, louresShifts.size) // M/T -> 08:00-13:00 (300m) + 14:00-17:00 (180m)
            assertEquals(480L, louresShifts.sumOf { it.workedMinutes!! })
            assertEquals("UCSP Norte", louresShifts.first().sourceEvidence.single().subUnit)
            // Alhandra and Forte da Casa keep all their legacy shifts intact
            assertTrue(snapshot.sources[0].result.shifts.isNotEmpty())
            assertTrue(snapshot.sources[1].result.shifts.isNotEmpty())
            // Calendar export uses sub-unit label cleanly for Loures shifts
            val calInput = calendarInput(ScreenState(false, settings, snapshot), LocalDate.of(2032, 5, 7), "source-3")
            assertEquals(2, calInput.candidates.size)
            assertTrue(calInput.candidates.all { it.fields!!.title == "Turno · ULS Loures · UCSP Norte" })
        } finally {
            prefs.removePlace(3)
        }
    }

    @Test
    fun preferencesAddPlaceAndSlotNamesPersistIndependentlyOfLegacySlots() = runBlocking {
        val prefs = Preferences(context)
        prefs.demo(DemoScenario.STANDARD)
        prefs.names("Pessoa Um", "Pessoa Dois")
        val slot3 = prefs.addPlace("IPO Lisboa · Internamento", PresetRegistry.IPO_LISBOA_INTERNAMENTO, "ANA IPO")
        try {
            assertTrue(slot3 >= 3)
            prefs.nameForSlot(slot3, "ANA IPO ATUALIZADA")
            val restored = Preferences(context).flow.first()
            assertEquals("Pessoa Um", restored.name1)
            assertEquals("Pessoa Dois", restored.name2)
            assertEquals("ANA IPO ATUALIZADA", restored.nameForSlot(slot3))
            assertEquals(OperatingCalendarPolicy.CONTINUOUS_24_7, restored.calendarPolicy("source-$slot3"))
            assertEquals(PresetRegistry.IPO_LISBOA_INTERNAMENTO, restored.place("source-$slot3").presetId)
            // Oversized >200-char name is rejected before persisting so decodePersonal can never fail on reopen
            assertTrue(runCatching { prefs.nameForSlot(slot3, "A".repeat(201)) }.isFailure)
            assertEquals("ANA IPO ATUALIZADA", Preferences(context).flow.first().nameForSlot(slot3))
            // Clearing preset back to null takes effect cleanly
            prefs.place(slot3, restored.place("source-$slot3").copy(presetId = null))
            assertNull(Preferences(context).flow.first().place("source-$slot3").presetId)
        } finally {
            prefs.removePlace(slot3)
        }
    }

    @Test
    fun repositoryDownloadsAndParsesSisqualPdfSourceEndToEnd() = runBlocking {
        // Minimal 100% synthetic vector SISQUAL PDF (22 Nov 2032 - 19 Dec 2032)
        val sb = StringBuilder("%PDF-1.4\n1 0 obj\n<< /Length ")
        val stream = StringBuilder("q\n1 0 0 -1 0 842 cm\n")
        fun draw(x: Double, y: Double, t: String) {
            stream.append("BT\n0 0 0 rg\n/F0 -8 Tf\n1 0 0 1 $x $y Tm\n($t) Tj\nET\n")
        }
        draw(40.0, 45.0, "Instituto Exemplo de Oncologia, EPE")
        draw(40.0, 58.0, "Cirurgia Geral (INT) - ENF - 4 Sem. - 22 de novembro de 2032 - 19 de dezembro de 2032")
        val wds = mapOf(1 to "seg", 2 to "ter", 3 to "qua", 4 to "qui", 5 to "sex", 6 to "sáb", 7 to "dom")
        val start = LocalDate.of(2032, 11, 21)
        for (i in 0 until 29) {
            val d = start.plusDays(i.toLong())
            val x = 160.0 + i * 14.0
            draw(x, 80.0, wds.getValue(d.dayOfWeek.value))
            draw(x, 90.0, if (d.dayOfMonth == 1 && d.monthValue == 12) "1-dez" else d.dayOfMonth.toString())
        }
        draw(40.0, 115.0, "90020")
        draw(75.0, 115.0, "ANA PDF MODELO")
        draw(160.0 + 1 * 14.0, 115.0, "M1")
        draw(160.0 + 6 * 14.0, 115.0, "N1") // Saturday night 27 Nov -> 28 Nov (600 min)
        stream.append("Q\n")
        val streamBytes = stream.toString().toByteArray(Charsets.ISO_8859_1)
        sb.append(streamBytes.size).append(" >>\nstream\n").append(stream).append("\nendstream\nendobj\n%%EOF\n")
        val pdfBytes = sb.toString().toByteArray(Charsets.ISO_8859_1)

        val baseUrl = "https://example.sharepoint.com/shared?doc="
        val demo1 = context.assets.open("demo-1.xlsx").use { it.readBytes() }
        val repo = LocalRepository(context, OfficialDownloader { address, dest, _ ->
            dest.writeBytes(if (address.endsWith("pdf")) pdfBytes else demo1)
            Download(false, Validators(address, "v-pdf"))
        })
        val inputs = listOf(
            ScheduleSourceInput("${baseUrl}1", "Pessoa Exemplo", "Alhandra", PresetRegistry.PRECISE_ALHANDRA),
            ScheduleSourceInput(),
            ScheduleSourceInput("${baseUrl}pdf", "ANA PDF MODELO", "IPO Lisboa · Internamento", PresetRegistry.IPO_LISBOA_INTERNAMENTO),
        )
        repo.configureSources(inputs)
        val prefs = Preferences(context)
        try {
            prefs.syncConfiguredSources(inputs)
            val settings = prefs.flow.first().copy(month = YearMonth.of(2032, 11))
            repo.refresh(settings)
            val snapshot = repo.load(settings)
            val ipoSource = snapshot.sources.single { it.id == "source-3" }
            assertNull(ipoSource.fetchError)
            assertNotNull(ipoSource.confirmedAt)
            assertEquals(2, ipoSource.result.shifts.size)
            assertEquals(1080L, ipoSource.result.shifts.sumOf { it.workedMinutes!! })
            // 24/7 policy keeps Saturday night shift visible in sourceShifts!
            val visible = sourceShifts(ScreenState(false, settings, snapshot)).filter { it.sourceId == "source-3" }
            assertEquals(2, visible.size)
        } finally {
            prefs.removePlace(3)
        }
    }
}
