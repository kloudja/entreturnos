package pt.escala.offline

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.time.YearMonth
import java.time.LocalTime
import java.math.BigDecimal
import escala.ScheduleParser
import escala.SourceConfig
import escala.ConfirmedTimes
import org.json.JSONArray
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
class OfflineTest {
    private fun fixtureSettings(name1: String = "Pessoa Exemplo", name2: String = "Pessoa Exemplo", month: YearMonth = YearMonth.of(2032, 5), scenario: DemoScenario = DemoScenario.TEST_BASELINE) = Settings(name1, name2, month, scenario)
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun publicBuildUsesMigratedPrivateSourcesAndKeepsTheirIdentity() = runBlocking {
        val sources = JSONArray()
        for (i in 1..2) {
            val hash = i.toString().repeat(64)
            val source = JSONObject()
                .put("name", "Pessoa Exemplo")
                .put("sha256", hash)
                .put("shareUrl", "https://synthetic.sharepoint.com/source-$i")
                .put("downloadedAt", 1L)
                .put("breaks", JSONObject().put("A", 0).put("B", 0))
                .put("times", JSONObject())
                .put("combined", true)
            sources.put(source)
            context.assets.open("demo-$i.xlsx").use { input ->
                File(context.filesDir, "official-$i-${hash.take(12)}.xlsx").outputStream().use { input.copyTo(it) }
            }
        }
        val config = JSONObject().put("month", "2032-05").put("sources", sources)
        File(context.noBackupFilesDir, "source-config.json").writeText(config.toString())
        val downloads = AtomicInteger()
        val repo = LocalRepository(context, OfficialDownloader { address, target, _ ->
            downloads.incrementAndGet()
            val i = address.last()
            context.assets.open("demo-$i.xlsx").use { input -> target.outputStream().use { input.copyTo(it) } }
            Download(false, Validators(address))
        })
        val settings = PersonalInputs(context).defaults()
        assertTrue(repo.hasOnlineSources())
        assertEquals("Pessoa Exemplo", settings.name1)
        assertEquals(YearMonth.of(2032, 5), settings.month)
        val before = repo.load(settings)
        assertEquals(listOf("source-1", "source-2"), before.sources.map { it.id })
        assertEquals(5, before.shifts.size)
        repo.refresh(settings)
        val after = repo.load(settings)
        assertEquals(2, downloads.get())
        assertEquals(before.shifts.map { it.stableId }.toSet(), after.shifts.map { it.stableId }.toSet())
        assertTrue(after.sources.all { it.confirmedAt != null && it.fetchError == null })
    }

    @Test fun fixturesNamesTotalsRejectedDatesAndCache() = runBlocking {
        val repo = LocalRepository(context)
        val snapshot = repo.load(fixtureSettings())
        assertEquals(5, snapshot.shifts.size)
        assertEquals(810L, acceptedMinutes(snapshot.shifts.filter { it.sourceId == "demo-1" }))
        assertEquals(540L, acceptedMinutes(snapshot.shifts.filter { it.sourceId == "demo-2" }))
        assertTrue(snapshot.warnings.any { it.code == "INVALID_DAY" && it.cell == "AF3" })
        assertTrue(snapshot.shifts.none { YearMonth.from(it.localDate) == YearMonth.of(2032, 4) })
        val cachedAt = snapshot.sources.map { it.cachedAt }
        assertEquals(cachedAt, repo.load(fixtureSettings()).sources.map { it.cachedAt })
        val other = repo.load(fixtureSettings(name1 = "Pessoa Exemplo Silva"))
        assertEquals(1, other.sources.first().result.shifts.size)
        assertEquals(snapshot.sources[1].result.shifts, other.sources[1].result.shifts)
        val empty = repo.load(fixtureSettings(name1 = "Sem correspondência", name2 = "Sem correspondência"))
        assertTrue(empty.shifts.isEmpty())
        assertTrue(empty.warnings.any { it.code == "PERSON_NOT_FOUND_IN_SOURCE" })
    }
    @Test fun corruptCacheIsReportedAndPreserved() = runBlocking {
        val repo = LocalRepository(context)
        repo.load(fixtureSettings())
        val file = File(context.filesDir, "demo-1.xlsx")
        file.writeText("invalid")
        val snapshot = repo.load(fixtureSettings())
        assertTrue(snapshot.warnings.any { it.code == "UNREADABLE_XLSX" })
        assertEquals("invalid", file.readText())
        assertTrue(snapshot.sources[1].result.shifts.isNotEmpty())
    }
    @Test fun preferencesPersistAcrossReadersAndMonthsAreIndependent() = runBlocking {
        val prefs = Preferences(context)
        prefs.names(" Pessoa Exemplo Silva ", "Pessoa Exemplo")
        prefs.month(YearMonth.of(2032, 4))
        val restored = Preferences(context).flow.first()
        assertEquals("Pessoa Exemplo Silva", restored.name1)
        assertEquals("Pessoa Exemplo", restored.name2)
        assertEquals(YearMonth.of(2032, 4), restored.month)
    }
    @Test fun rotationRetainsViewModelAndActivityCanStart() {
        val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        val before = androidx.lifecycle.ViewModelProvider(controller.get())[ScheduleViewModel::class.java]
        val configuration = android.content.res.Configuration(controller.get().resources.configuration)
        configuration.orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE
        controller.configurationChange(configuration)
        val after = androidx.lifecycle.ViewModelProvider(controller.get())[ScheduleViewModel::class.java]
        assertSame(before, after)
        controller.pause().stop().destroy()
    }
    @Test fun scenariosSetNamesAndMonthTogether() = runBlocking {
        val preferences = Preferences(context)
        preferences.demo(DemoScenario.INDEPENDENT_NAMES)
        val names = preferences.flow.first()
        assertEquals("Pessoa Exemplo Silva", names.name1)
        assertEquals("Pessoa Exemplo", names.name2)
        assertEquals(YearMonth.of(2032, 5), names.month)
        preferences.demo(DemoScenario.REJECTED_DATES)
        val rejected = preferences.flow.first()
        assertEquals(YearMonth.of(2032, 4), rejected.month)
        assertEquals("Pessoa Exemplo", rejected.name1)
        assertEquals(DemoScenario.REJECTED_DATES, rejected.scenario)
    }
    @Test fun simulatedFailureDoesNotModifyCachedFiles() = runBlocking {
        val repository = LocalRepository(context)
        repository.load(fixtureSettings())
        val file = File(context.filesDir, "demo-1.xlsx")
        val bytes = file.readBytes()
        val time = file.lastModified()
        try {
            repository.load(fixtureSettings(scenario = DemoScenario.READ_ERROR))
            fail("Expected explicit demo failure")
        } catch (_: DemoReadException) { /* The UI identifies this as a simulated local error. */ }
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(time, file.lastModified())
        assertEquals(5, repository.load(fixtureSettings()).shifts.size)
    }
    @Test fun ratesPersistWithoutChangingSourceNames() = runBlocking {
        val prefs = Preferences(context)
        prefs.demo(DemoScenario.TEST_BASELINE)
        assertEquals(1600L, prefs.flow.first().rate1Cents)
        prefs.rates(2050, 1750)
        val restored = Preferences(context).flow.first()
        assertEquals(2050L, restored.rate1Cents)
        assertEquals(1750L, restored.rate2Cents)
        assertEquals("Pessoa Exemplo", restored.name1)
    }
    @Test fun rateChangesRepriceEveryMonthAndInvalidWritesPreserveAllPreferencesAndCache() = runBlocking {
        val prefs = Preferences(context)
        prefs.demo(DemoScenario.TEST_BASELINE)
        prefs.names("Pessoa Exemplo", "Pessoa Exemplo Silva")
        prefs.month(YearMonth.of(2032, 6))
        prefs.rates(1600, 1600)
        val before = prefs.flow.first()
        val shifts = LocalRepository(context).load(fixtureSettings()).shifts
        val twoMonths = shifts + shifts.map { it.copy(localDate = it.localDate.minusMonths(1),
            startLocalDateTime = it.startLocalDateTime.minusMonths(1), endLocalDateTime = it.endLocalDateTime.minusMonths(1)) }
        fun selected(month: YearMonth) = twoMonths.filter { YearMonth.from(it.localDate) == month }
        assertTrue(selected(before.month).isEmpty())
        assertEquals(BigDecimal("360.00"), monthlyEarnings(selected(before.month.minusMonths(1)), before))
        val files = (1..2).map { File(context.filesDir, "demo-$it.xlsx") }
        val bytes = files.map { it.readBytes() }
        val dates = files.map { it.lastModified() }
        prefs.rates(2050, 1750)
        val restored = Preferences(context).flow.first()
        val expectedPersonal=before.configuration().let { p -> p.copy(places=p.places + mapOf(1 to p.place("source-1").copy(rates=listOf(RatePoint(RATE_BEGIN,2050))),2 to p.place("source-2").copy(rates=listOf(RatePoint(RATE_BEGIN,1750))))) }
        assertEquals(before.copy(rate1Cents = 2050, rate2Cents = 1750,personal=expectedPersonal), restored)
        // The legacy operation explicitly selects all-history pricing; dated changes have separate tests.
        for (month in listOf(before.month.minusMonths(1), before.month.minusMonths(2))) {
            assertEquals(BigDecimal("434.25"), monthlyEarnings(selected(month), restored.copy(month = month)))
        }
        prefs.month(YearMonth.of(2032, 5))
        assertEquals(restored.copy(month = YearMonth.of(2032, 5)), Preferences(context).flow.first())
        for ((a, b) in listOf(-1L to 1750L, 2050L to 1000000L)) {
            val saved = Preferences(context).flow.first()
            try { prefs.rates(a, b); fail("Invalid prices must not be saved") }
            catch (_: IllegalArgumentException) { }
            assertEquals(saved, Preferences(context).flow.first())
        }
        files.forEachIndexed { i, file -> assertArrayEquals(bytes[i], file.readBytes()); assertEquals(dates[i], file.lastModified()) }
    }
    @Test fun parsedOvernightPartialMinutesAndConfirmedPausesFeedPayWithoutElapsedHourFallback() = runBlocking {
        LocalRepository(context).load(fixtureSettings()) // Reuse only the existing synthetic workbook.
        val config = SourceConfig("source-1", APP_PERSON_KEY, "Pessoa Exemplo", allowCombinedCodes = true,
            unpaidBreakByCode = mapOf("A" to 7, "B" to 17),
            confirmedTimesByCode = mapOf("A" to ConfirmedTimes(LocalTime.of(23, 40), LocalTime.of(0, 11))))
        val parser = ScheduleParser()
        val path = File(context.filesDir, "demo-1.xlsx").toPath()
        val parsed = parser.parse(path, config)
        assertEquals(3, parsed.shifts.size)
        assertEquals(301L, acceptedMinutes(parsed.shifts)) // 24 + 253 + 24; no gap between periods paid.
        assertTrue(parsed.shifts.filter { it.elapsedMinutes == 31L }.all { it.endLocalDateTime.toLocalDate() == it.localDate.plusDays(1) })
        assertEquals(BigDecimal("80.27"), monthlyEarnings(parsed.shifts, Settings()))
        val unknown = parser.parse(path, config.copy(unpaidBreakByCode = mapOf("A" to 7)))
        assertNull(acceptedMinutes(unknown.shifts))
        assertNull(monthlyEarnings(unknown.shifts, Settings()))
        assertTrue(personalNotices(Snapshot(listOf(SourceData("source-1", unknown, 0))), YearMonth.of(2032, 5)).any { it.message.contains("pausa") })
    }
    @Test fun genericDefaultNeverPretendsSyntheticDataAreOfficial() = runBlocking {
        assertFalse(Settings().synthetic)
        assertTrue(Settings().name1.isBlank())
        try { LocalRepository(context).load(Settings()); fail("Official data must not be fabricated") }
        catch (_: OfficialDataMissingException) { }
    }
    @Test fun unknownBreakNeverBecomesCompleteTotal() = runBlocking {
        val shift = LocalRepository(context).load(fixtureSettings()).shifts.first()
        assertNull(acceptedMinutes(listOf(shift.copy(workedMinutes = null))))
        assertEquals("4 h 30 min", hours(270))
    }
}
