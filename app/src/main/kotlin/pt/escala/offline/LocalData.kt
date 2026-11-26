package pt.escala.offline

import android.content.Context
import android.util.AtomicFile
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import escala.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream
import java.time.*
import org.json.JSONObject

const val APP_PERSON_KEY = "local-person"
private val Context.settings by preferencesDataStore("settings")
enum class DemoScenario(val title: String, val description: String) {
    STANDARD("Escala oficial", "Voltar aos dois ficheiros oficiais e à configuração pessoal."),
    REJECTED_DATES("Data inválida (teste sintético)", "Um dia impossível é rejeitado. Este cenário usa dados fictícios."),
    EMPTY("Nome sem correspondência (teste)", "Demonstra o estado vazio com um nome fictício inexistente."),
    READ_ERROR("Erro de leitura (simulado)", "Falha local explícita; os ficheiros oficiais não são alterados."),
    CUSTOM("Configuração manual", "Mês ou nomes alterados por si."),
    TEST_BASELINE("Fixture de teste automático", "Apenas para testes determinísticos."),
    INDEPENDENT_NAMES("Fixture de nomes", "Apenas para testes automáticos.")
}
enum class AppAppearance(val label: String) {
    LIGHT("Claro"),
    DARK("Escuro"),
    SYSTEM("Igual ao telemóvel");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        LIGHT -> false
        DARK -> true
        SYSTEM -> systemDark
    }
}

data class Settings(
    val name1: String = "", val name2: String = "",
    val month: YearMonth = YearMonth.now(ZoneId.of("Europe/Lisbon")),
    val scenario: DemoScenario = DemoScenario.STANDARD,
    val rate1Cents: Long = 1600, val rate2Cents: Long = 1600, val personal: PersonalState? = null
) {
    val synthetic get() = scenario in setOf(DemoScenario.TEST_BASELINE, DemoScenario.INDEPENDENT_NAMES, DemoScenario.REJECTED_DATES, DemoScenario.EMPTY)
    fun rate(id: String) = rateAt(id, month.atEndOfMonth())
}
class DemoReadException : Exception()
class OfficialDataMissingException : Exception()
class PersonalInputs(private val context: Context) {
    private val stored = File(context.noBackupFilesDir, "source-config.json")
    private val json: JSONObject? by lazy {
        when {
            BuildConfig.PERSONAL_DATA -> context.assets.open("bootstrap.json").bufferedReader().use { JSONObject(it.readText()) }
            stored.isFile -> JSONObject(AtomicFile(stored).readFully().decodeToString())
            else -> null
        }
    }
    fun persistPackaged() {
        if (!BuildConfig.PERSONAL_DATA) return
        synchronized(persistenceLock) {
            val config = checkNotNull(json).toString().encodeToByteArray()
            for (i in 1..2) {
                val file = officialSeed(context, i, checkNotNull(source(i)))
                if (!file.exists()) context.assets.open("official-$i.xlsx").use { it.writeAtomicallyTo(file) }
            }
            if (!stored.isFile || !AtomicFile(stored).readFully().contentEquals(config)) {
                config.inputStream().use { it.writeAtomicallyTo(stored) }
            }
        }
    }
    fun defaults(): Settings = json?.let { Settings(it.getJSONArray("sources").getJSONObject(0).getString("name"), it.getJSONArray("sources").getJSONObject(1).getString("name"), YearMonth.parse(it.getString("month"))) } ?: Settings()
    fun source(i: Int): JSONObject? = json?.getJSONArray("sources")?.getJSONObject(i - 1)

    private companion object {
        val persistenceLock = Any()
    }
}

private fun officialSeed(context: Context, i: Int, data: JSONObject): File =
    File(context.filesDir, "official-$i-${data.getString("sha256").take(12)}.xlsx")

private fun InputStream.writeAtomicallyTo(file: File) {
    val atomic = AtomicFile(file)
    val output = atomic.startWrite()
    try {
        copyTo(output)
        atomic.finishWrite(output)
    } catch (e: Exception) {
        atomic.failWrite(output)
        throw e
    }
}
class Preferences(private val context: Context) {
    private val defaults = PersonalInputs(context).defaults()
    private val n1 = stringPreferencesKey("name1")
    private val n2 = stringPreferencesKey("name2")
    private val month = stringPreferencesKey("month")
    private val scenario = stringPreferencesKey("scenario")
    private val officialName1 = stringPreferencesKey("official-name1")
    private val officialName2 = stringPreferencesKey("official-name2")
    private val officialMonth = stringPreferencesKey("official-month")
    private val schema = intPreferencesKey("schema")
    private val r1 = longPreferencesKey("rate1Cents")
    private val r2 = longPreferencesKey("rate2Cents")
    private val personal = stringPreferencesKey("personal-v1")
    private val appearanceKey = stringPreferencesKey("app-appearance")
    val appearance: Flow<AppAppearance> = context.settings.data.map { p ->
        AppAppearance.entries.firstOrNull { it.name == p[appearanceKey] } ?: AppAppearance.LIGHT
    }.distinctUntilChanged()
    val flow: Flow<Settings> = context.settings.data.map { p ->
        if (p[schema] != 2) defaults else Settings(p[n1]?.takeIf { it.isNotBlank() } ?: defaults.name1, p[n2]?.takeIf { it.isNotBlank() } ?: defaults.name2,
            runCatching { YearMonth.parse(p[month]) }.getOrDefault(defaults.month),
            runCatching { DemoScenario.valueOf(p[scenario] ?: "STANDARD") }.getOrDefault(DemoScenario.STANDARD), p[r1] ?: 1600, p[r2] ?: 1600,
            decodePersonal(p[personal],p[r1] ?: 1600,p[r2] ?: 1600))
    }.distinctUntilChanged()
    suspend fun setAppearance(value: AppAppearance) {
        context.settings.edit { it[appearanceKey] = value.name }
    }
    private suspend fun edit(action: (MutablePreferences) -> Unit) {
        context.settings.edit {
            if (it[schema] != 2) {
                it[n1] = defaults.name1; it[n2] = defaults.name2; it[month] = defaults.month.toString()
                it[scenario] = "STANDARD"; it[r1] = 1600; it[r2] = 1600; it[schema] = 2
            }
            action(it)
        }
    }
    suspend fun names(a: String, b: String) { require(a.isNotBlank() && b.isNotBlank()); edit { it[n1] = a.trim(); it[n2] = b.trim() } }
    suspend fun month(value: YearMonth) { edit { it[month] = value.toString() } }
    private fun state(p: MutablePreferences) = decodePersonal(p[personal],p[r1] ?: 1600,p[r2] ?: 1600)
    suspend fun rates(a: Long, b: Long) {
        require(a in 0..999999 && b in 0..999999)
        edit { p -> val current=state(p); p[r1] = a; p[r2] = b
            p[personal]=encodePersonal(current.copy(places=current.places + mapOf(1 to current.place("source-1").copy(rates=listOf(RatePoint(RATE_BEGIN,a))),2 to current.place("source-2").copy(rates=listOf(RatePoint(RATE_BEGIN,b)))))) }
    }
    suspend fun place(id: Int, value: PlacePreference) { require(id in 1..2); validatePlace(value); edit { p -> val current=state(p); p[personal]=encodePersonal(current.copy(places=current.places+(id to value))) } }
    suspend fun price(id: Int?, cents: Long, from: LocalDate?, inherit: Boolean) {
        require(cents in 0..999999 && (id == null || id in 1..2) && (id != null || !inherit))
        edit { p -> val current=state(p)
            val next=if(id==null) current.copy(globalRates=changeRate(current.globalRates,cents,from)) else {
                val place=current.places.getValue(id)
                val points=if(inherit && from==null) null else changeRate(place.rates ?: listOf(RatePoint(RATE_BEGIN,-1)),if(inherit) -1 else cents,from)
                current.copy(places=current.places+(id to place.copy(rates=points)))
            }
            p[personal]=encodePersonal(next)
        }
    }
    suspend fun shiftEdit(shift: Shift, settings: Settings, value: ShiftEdit) {
        validateEdit(value)
        require(value.group == shiftGroup(shift,settings) && value.stableId == shift.stableId)
        edit { p -> val current=state(p)
            val currentName=if(shift.sourceId.endsWith("1")) p[n1] else p[n2]
            require(normalizeName(currentName ?: "") == normalizeName(if(shift.sourceId.endsWith("1")) settings.name1 else settings.name2))
            current.edits.firstOrNull { it.id==value.id }?.let { require(it.group==value.group || editSource(it,settings)==shift.sourceId) }
            p[personal]=encodePersonal(current.copy(edits=current.edits.filterNot { it.id==value.id }+(if(value.meaningful) listOf(value) else emptyList())))
        }
    }
    suspend fun demo(value: DemoScenario) {
        require(value != DemoScenario.CUSTOM)
        edit {
            val official = it[scenario] == DemoScenario.STANDARD.name || it[scenario] == DemoScenario.CUSTOM.name
            if (value == DemoScenario.STANDARD) {
                if (!official) {
                    it[n1] = it.remove(officialName1) ?: defaults.name1
                    it[n2] = it.remove(officialName2) ?: defaults.name2
                    it[month] = it.remove(officialMonth) ?: defaults.month.toString()
                }
                it[scenario] = value.name
                return@edit
            }
            if (official) {
                it[officialName1] = it[n1] ?: defaults.name1
                it[officialName2] = it[n2] ?: defaults.name2
                it[officialMonth] = it[month] ?: defaults.month.toString()
            }
            it[scenario] = value.name
            val synthetic = Settings(scenario = value).synthetic
            it[month] = if (value == DemoScenario.REJECTED_DATES) "2032-04" else if (synthetic) "2032-05" else defaults.month.toString()
            it[n1] = when (value) {
                DemoScenario.INDEPENDENT_NAMES -> "Pessoa Exemplo Silva"
                DemoScenario.EMPTY -> "Pessoa Sem Correspondência"
                else -> if (synthetic) "Pessoa Exemplo" else defaults.name1
            }
            it[n2] = if (value == DemoScenario.EMPTY) "Pessoa Sem Correspondência" else if (synthetic) "Pessoa Exemplo" else defaults.name2
        }
    }
}
data class SourceData(val id: String, val result: ParseResult, val cachedAt: Long, val downloadedAt: Long? = null,
    val attemptedAt: Long? = null, val confirmedAt: Long? = null, val fetchError: String? = null, val contentKey: String? = null)
data class Snapshot(val sources: List<SourceData>) {
    val aggregation = aggregate(sources.flatMap { it.result.shifts })
    val warnings = (sources.flatMap { it.result.warnings } + aggregation.warnings).distinct()
    val shifts get() = aggregation.shifts
    val months get() = shifts.map { YearMonth.from(it.localDate) }.distinct().sortedDescending()
}
fun label(id: String) = when (id) { "source-1" -> "Alhandra"; "source-2" -> "Forte da Casa"; "demo-1" -> "Local A"; else -> "Local B" }
fun hours(minutes: Long) = "${minutes / 60} h ${minutes % 60} min"
fun acceptedMinutes(shifts: List<Shift>): Long? = if (shifts.any { it.workedMinutes == null }) null else shifts.sumOf { it.workedMinutes!! }
class LocalRepository(private val context: Context,
    private val downloader: OfficialDownloader = HttpsOfficialDownloader(),
    sourceInput: ((Int) -> JSONObject?)? = null) {
    private val personalInputs = PersonalInputs(context)
    private val sourceInput = sourceInput ?: personalInputs::source
    private val locks = List(2) { Mutex() }
    private val guards = List(2) { Any() }
    private val storageFailures = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private fun stateFile(i: Int) = File(context.filesDir, "sync-$i.json")
    private fun metadata(i: Int): JSONObject = synchronized(guards[i - 1]) {
        try { JSONObject(stateFile(i).readText()) } catch (_: java.io.FileNotFoundException) { JSONObject() }
    }
    private fun store(i: Int, value: JSONObject) = synchronized(guards[i - 1]) {
        val pending = File.createTempFile("state-$i-", ".pending", context.filesDir)
        try {
            pending.outputStream().use { output -> output.write(value.toString().toByteArray()); output.fd.sync() }
            // Fail closed if atomic replacement is unavailable; never truncate the committed pointer.
            java.nio.file.Files.move(pending.toPath(), stateFile(i).toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { pending.delete() }
    }
    private fun config(i: Int, settings: Settings, data: JSONObject?): SourceConfig {
        val breaks = data?.getJSONObject("breaks")?.let { obj -> obj.keys().asSequence().associateWith { obj.getInt(it) } } ?: mapOf("A" to 0, "B" to 0)
        val times = data?.getJSONObject("times")?.let { obj -> obj.keys().asSequence().associateWith { val parts = obj.getString(it).split('/'); ConfirmedTimes(LocalTime.parse(parts[0]), LocalTime.parse(parts[1])) } } ?: emptyMap()
        return SourceConfig(if (data == null) "demo-$i" else "source-$i", APP_PERSON_KEY, if (i == 1) settings.name1 else settings.name2,
            allowCombinedCodes = data?.getBoolean("combined") ?: true, unpaidBreakByCode = breaks, confirmedTimesByCode = times)
    }
    private fun seed(i: Int, data: JSONObject?): File = synchronized(guards[i - 1]) {
        val asset = if (data == null) "demo-$i.xlsx" else "official-$i.xlsx"
        val file = if (data == null) File(context.filesDir, asset) else officialSeed(context, i, data)
        if (!file.exists()) context.assets.open(asset).use { it.writeAtomicallyTo(file) }
        file
    }
    private fun cached(i: Int, data: JSONObject?, meta: JSONObject): File =
        if (meta.has("file")) File(context.filesDir, meta.getString("file")) else seed(i, data)
    private fun JSONObject.time(key: String): Long? = if (has(key)) getLong(key) else null

    fun hasOnlineSources(): Boolean = (1..2).any { sourceInput(it)?.optString("shareUrl")?.isNotBlank() == true }

    /** Sources run independently. Only a fully read candidate can change the atomic pointer. */
    suspend fun refresh(settings: Settings, changed: () -> Unit = {}) = coroutineScope {
        if (settings.synthetic || settings.scenario == DemoScenario.READ_ERROR) return@coroutineScope
        (1..2).map { i -> async(Dispatchers.IO) {
          if (!settings.enabled("source-$i")) return@async
          try {
            val data = sourceInput(i) ?: return@async
            val url = data.optString("shareUrl").takeIf { it.isNotBlank() } ?: return@async
            locks[i - 1].withLock {
                storageFailures.remove(i)
                val meta = metadata(i)
                val pending = File.createTempFile("incoming-$i-", ".xlsx", context.cacheDir)
                try {
                    meta.put("attempt", System.currentTimeMillis()).put("error", "interrupted")
                    store(i, meta); changed()
                    val current = cached(i, data, meta)
                    val readable = ScheduleParser().parse(current.toPath(), config(i, settings, data)).warnings.none { it.code == "UNREADABLE_XLSX" }
                    val validators = if (readable && meta.has("validatorUrl")) Validators(meta.getString("validatorUrl"), meta.optString("etag").takeIf { it.isNotEmpty() }, meta.optString("modified").takeIf { it.isNotEmpty() }) else null
                    val response = downloader.fetch(url, pending, validators)
                    currentCoroutineContext().ensureActive()
                    val now = System.currentTimeMillis()
                    if (!response.unchanged) {
                        java.util.zip.ZipFile(pending).use { zip ->
                            if (zip.getEntry("[Content_Types].xml") == null || zip.getEntry("xl/workbook.xml") == null) throw FetchFailure("invalid")
                        }
                        val parsed = ScheduleParser().parse(pending.toPath(), config(i, settings, data))
                        if (parsed.warnings.any { it.code == "UNREADABLE_XLSX" }) throw FetchFailure("invalid")
                        // Personal warnings and removed shifts are published from the new copy, even if empty.
                        currentCoroutineContext().ensureActive()
                        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(pending.readBytes()).joinToString("") { "%02x".format(it) }
                        val target = File(context.filesDir, "online-$i-$hash.xlsx")
                        java.nio.file.Files.move(pending.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        meta.put("file", target.name).put("cachedAt", target.lastModified()).put("downloadedAt", now)
                    } else if (!readable || validators == null) throw FetchFailure("invalid304")
                    meta.put("success", now).remove("error")
                    meta.put("validatorUrl", response.validators.url)
                    meta.put("etag", response.validators.etag ?: "").put("modified", response.validators.modified ?: "")
                    store(i, meta)
                } catch (e: CancellationException) {
                    // A process death retains "interrupted"; explicit cancellation records it immediately.
                    meta.put("error", "cancelled"); store(i, meta); throw e
                } catch (e: Exception) {
                    // Reload committed metadata: a candidate must never leak into a failure state.
                    val previous = metadata(i)
                    previous.put("error", when (e) { is FetchFailure -> e.reason; is java.net.SocketTimeoutException -> "timeout"; is java.util.zip.ZipException -> "invalid"; else -> "network" })
                    store(i, previous)
                } finally { pending.delete(); changed() }
            }
          } catch (e: CancellationException) { throw e }
          catch (_: Exception) { storageFailures[i] = System.currentTimeMillis(); changed() }
        } }.awaitAll()
    }

    suspend fun load(settings: Settings): Snapshot = withContext(Dispatchers.IO) {
        personalInputs.persistPackaged()
        if (settings.scenario == DemoScenario.READ_ERROR) throw DemoReadException()
        val sources = (1..2).filter { settings.enabled("source-$it") }.map { i ->
            val data = if (settings.synthetic) null else sourceInput(i) ?: throw OfficialDataMissingException()
            val id = if (settings.synthetic) "demo-$i" else "source-$i"
            val meta = if (data == null) JSONObject() else try { metadata(i) } catch (_: Exception) { storageFailures[i] = System.currentTimeMillis(); JSONObject() }
            var cachedAt = meta.time("cachedAt") ?: 0L
            val result = try {
                val file = cached(i, data, meta)
                cachedAt = meta.time("cachedAt") ?: file.lastModified()
                ScheduleParser().parse(file.toPath(), config(i, settings, data))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { ParseResult(emptyList(), listOf(ParseWarning(id, null, null, "UNREADABLE_XLSX", APP_PERSON_KEY)), 0, 0) }
            SourceData(id, result, cachedAt, meta.time("downloadedAt") ?: data?.getLong("downloadedAt"),
                storageFailures[i] ?: meta.time("attempt"), meta.time("success"),
                if (storageFailures.containsKey(i)) "storage" else meta.optString("error").takeIf { it.isNotEmpty() && !(it == "interrupted" && locks[i - 1].isLocked) },
                meta.optString("file").ifBlank { data?.optString("sha256") ?: "demo-$i" })
        }
        Snapshot(sources)
    }
}
