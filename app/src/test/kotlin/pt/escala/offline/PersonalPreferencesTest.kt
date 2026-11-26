package pt.escala.offline

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28,34])
class PersonalPreferencesTest {
    private val context get()=ApplicationProvider.getApplicationContext<Application>()
    @Test fun appearanceDefaultsToLightAndDoesNotModifyTheSchedule() = runBlocking {
        val prefs = Preferences(context)
        assertEquals(AppAppearance.LIGHT, prefs.appearance.first())
        assertFalse(AppAppearance.LIGHT.isDark(systemDark = true))
        assertTrue(AppAppearance.DARK.isDark(systemDark = false))
        assertTrue(AppAppearance.SYSTEM.isDark(systemDark = true))
        assertFalse(AppAppearance.SYSTEM.isDark(systemDark = false))
        prefs.demo(DemoScenario.TEST_BASELINE)
        val schedule = prefs.flow.first()
        prefs.setAppearance(AppAppearance.DARK)
        assertEquals(AppAppearance.DARK, Preferences(context).appearance.first())
        assertEquals(schedule, prefs.flow.first())
    }
    @Test fun leavingDemoRestoresBothOfficialNamesAndMonth() = runBlocking {
        val prefs = Preferences(context)
        val month = YearMonth.of(2031, 12)
        prefs.demo(DemoScenario.STANDARD)
        prefs.names("Perfil A Exemplo", "Perfil B Exemplo")
        prefs.month(month)
        val official = prefs.flow.first()
        prefs.demo(DemoScenario.REJECTED_DATES)
        assertEquals("Pessoa Exemplo", prefs.flow.first().name1)
        prefs.demo(DemoScenario.READ_ERROR)
        prefs.demo(DemoScenario.EMPTY)
        prefs.month(month.plusMonths(2))
        prefs.demo(DemoScenario.STANDARD)
        assertEquals(official, prefs.flow.first())
    }
    @Test fun legacyRatesMigrateAndNewPersonalStateRoundTripsIncludingNotes() {
        val legacy=decodePersonal(null,2000,1600)
        assertEquals(2000,legacy.rate("source-1",LocalDate.of(2026,10,29))); assertNull(legacy.place("source-2").rates)
        val s=testShift(); val config=Settings("Pessoa Exemplo","Pessoa Exemplo")
        val edit=ShiftEdit("persisted",shiftGroup(s,config),shiftEvidence(s),s.stableId,s.startLocalDateTime,s.endLocalDateTime,Attendance.MISSED,
            listOf(ExtraPeriod(LocalTime.of(18,7),LocalTime.of(19,21))),"Nota privada")
        val state=legacy.copy(edits=listOf(edit),places=legacy.places+(1 to legacy.place("source-1").copy(address="Rua de Exemplo",palette=3,enabled=false)))
        assertEquals(state,decodePersonal(encodePersonal(state),1600,1600))
        assertTrue(runCatching { decodePersonal("inválido",1600,1600) }.isFailure)
    }
    @Test fun persistedNotesSurvivePricePlaceAndRepositoryRefreshes() = runBlocking {
        val prefs=Preferences(context); prefs.demo(DemoScenario.TEST_BASELINE)
        val initial=prefs.flow.first(); val place1=initial.place("source-1"); val place2=initial.place("source-2")
        val s=testShift(source="demo-1"); val e=ShiftEdit("test-persistent-note",shiftGroup(s,initial),shiftEvidence(s),s.stableId,s.startLocalDateTime,s.endLocalDateTime,
            Attendance.MISSED,listOf(ExtraPeriod(LocalTime.of(18,7),LocalTime.of(19,21))),"Nota que deve sobreviver")
        try {
            prefs.shiftEdit(s,initial,e)
            prefs.place(1,place1.copy(palette=4,address="Morada de teste"))
            prefs.price(1,2300,LocalDate.of(2032,5,15),false)
            val saved=Preferences(context).flow.first()
            LocalRepository(context).load(saved); LocalRepository(context).refresh(saved)
            assertEquals(e,Preferences(context).flow.first().configuration().edits.single { it.id==e.id })
            assertEquals(2300,saved.rateAt("demo-1",LocalDate.of(2032,5,16)))
            assertEquals(initial.rateAt("demo-1",LocalDate.of(2032,5,14)),saved.rateAt("demo-1",LocalDate.of(2032,5,14)))
            val before=prefs.flow.first()
            assertTrue(runCatching { prefs.place(1,place1.copy(mapsUrl="https://evil.invalid")) }.isFailure)
            assertEquals(before,prefs.flow.first())
        } finally {
            prefs.shiftEdit(s,initial,e.copy(attendance=Attendance.AUTO,extras=emptyList(),note=""))
            prefs.place(1,place1); prefs.place(2,place2); prefs.rates(1600,1600)
        }
    }
    @Test fun disabledSourcesDoNotReadInputsOrAttemptDownloads() = runBlocking {
        val p=PersonalState(places=mapOf(1 to PlacePreference(enabled=false),2 to PlacePreference(enabled=false)))
        val settings=Settings(personal=p); var calls=0
        val repo=LocalRepository(context,sourceInput={calls++;error("Must not read disabled source")})
        repo.refresh(settings); assertTrue(repo.load(settings).sources.isEmpty()); assertEquals(0,calls)
    }
    @Test fun disablingOneSourceKeepsOtherSourceReadableAndRefreshable() = runBlocking {
        val calls=mutableListOf<Int>(); var downloads=0
        val bytes=context.assets.open("demo-2.xlsx").use { it.readBytes() }
        java.io.File(context.filesDir,"official-2-unit.xlsx").writeBytes(bytes)
        val repo=LocalRepository(context,OfficialDownloader { url,file,_ -> downloads++; assertTrue(url.endsWith("2")); file.writeBytes(bytes); Download(false,Validators(url)) }) { id ->
            calls+=id; check(id==2)
            org.json.JSONObject().put("name","Pessoa Exemplo").put("sha256","unit").put("downloadedAt",1L).put("combined",true)
                .put("breaks",org.json.JSONObject().put("A",0).put("B",0)).put("times",org.json.JSONObject()).put("shareUrl","https://example.invalid/2")
        }
        val config=Settings("Pessoa Exemplo","Pessoa Exemplo",personal=PersonalState(places=mapOf(1 to PlacePreference(enabled=false),2 to PlacePreference())))
        assertEquals(listOf("source-2"),repo.load(config).sources.map { it.id })
        repo.refresh(config); val fresh=repo.load(config)
        assertEquals(1,downloads); assertTrue(calls.all { it==2 }); assertEquals(2,fresh.shifts.size); assertNull(fresh.sources.single().fetchError)
    }
}
