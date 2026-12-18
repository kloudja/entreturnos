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
import java.io.FileNotFoundException
import java.io.InputStream
import java.time.*
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

const val APP_PERSON_KEY = "local-person"
internal const val MAX_WORKPLACES = 20
internal const val MAX_NAME_LENGTH = 200
private val Context.settings by preferencesDataStore("settings")
enum class DemoScenario(val title: String, val description: String) {
    STANDARD("Escala oficial", "Voltar aos ficheiros oficiais e à configuração pessoal."),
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
    val rate1Cents: Long = 1600, val rate2Cents: Long = 1600, val personal: PersonalState? = null,
    val namesBySlot: Map<Int, String> = emptyMap(),
) {
    val synthetic get() = scenario in setOf(DemoScenario.TEST_BASELINE, DemoScenario.INDEPENDENT_NAMES, DemoScenario.REJECTED_DATES, DemoScenario.EMPTY)
    fun rate(id: String) = rateAt(id, month.atEndOfMonth())
}
class DemoReadException : Exception()
class OfficialDataMissingException : Exception()

internal data class ScheduleSourceInput(
    val url: String = "",
    val name: String = "",
    val displayName: String = "",
    val presetId: String? = null,
)

internal fun validScheduleSources(sources: List<ScheduleSourceInput>): Boolean =
    sources.isNotEmpty() && sources.size <= MAX_WORKPLACES && sources.any { it.url.isNotBlank() } && sources.all {
        it.url.isBlank() || (isSharePointLink(it.url.trim()) && it.name.isNotBlank() && it.name.trim().length <= MAX_NAME_LENGTH)
    }

class PersonalInputs(private val context: Context) {
    private val stored = File(context.noBackupFilesDir, "source-config.json")
    private val packaged: JSONObject? by lazy {
        if (BuildConfig.PERSONAL_DATA) context.assets.open("bootstrap.json").bufferedReader().use { JSONObject(it.readText()) } else null
    }
    private fun readStoredConfig(): String? = try {
        AtomicFile(stored).readFully().decodeToString()
    } catch (_: FileNotFoundException) { null }

    private fun storedConfig(): JSONObject? = readStoredConfig()?.let(::JSONObject)

    internal fun backupConfig(): String? = synchronized(persistenceLock) { readStoredConfig() }

    internal fun restoreConfig(raw: String?) = synchronized(persistenceLock) {
        if (raw == null) java.nio.file.Files.deleteIfExists(stored.toPath())
        else stored.replaceJson(JSONObject(raw))
        Unit
    }

    private fun currentConfig(): JSONObject? {
        val previous = storedConfig()
        return previous?.takeIf { it.optBoolean("configuredInApp") } ?: packaged ?: previous
    }

    fun sourceCount(): Int = synchronized(persistenceLock) {
        maxOf(2, currentConfig()?.optJSONArray("sources")?.length() ?: 2)
    }

    fun persistPackaged() = synchronized(persistenceLock) {
        val config = packaged ?: return@synchronized
        val previous = storedConfig()
        if (previous?.optBoolean("configuredInApp") == true) return@synchronized
        val arr = config.getJSONArray("sources")
        for (i in 1..arr.length()) {
            val item = arr.optJSONObject(i - 1) ?: continue
            val file = officialSeed(context, i, item)
            if (!file.isFile) context.assets.open("official-$i.xlsx").use { it.writeAtomicallyTo(file) }
        }
        if (previous?.toString() != config.toString()) {
            stored.replaceJson(config)
        }
    }

    internal fun save(sources: List<ScheduleSourceInput>) {
        require(validScheduleSources(sources))
        synchronized(persistenceLock) {
            val previous = currentConfig()
            val prevSources = previous?.optJSONArray("sources")
            val configured = JSONArray()
            for ((index, input) in sources.withIndex()) {
                val url = input.url.trim()
                val old = prevSources?.optJSONObject(index)
                val source = when {
                    url.isEmpty() -> JSONObject.NULL
                    old?.optString("shareUrl") == url -> {
                        val updated = JSONObject(old.toString())
                        if (input.name.isNotBlank()) updated.put("name", input.name.trim())
                        if (input.displayName.isNotBlank()) updated.put("displayName", input.displayName.trim())
                        if (input.presetId != null) updated.put("presetId", input.presetId) else updated.remove("presetId")
                        updated
                    }
                    else -> {
                        val preset = PresetRegistry.find(input.presetId)
                        val defaultCombined = if (old != null && old.has("combined")) old.optBoolean("combined") else (preset?.allowCombinedCodes ?: false)
                        JSONObject().put("name", input.name.trim()).put("shareUrl", url).put("cacheScope", sha256(url.encodeToByteArray()))
                            .put("combined", defaultCombined)
                            .put("breaks", old?.optJSONObject("breaks") ?: JSONObject())
                            .put("times", old?.optJSONObject("times") ?: JSONObject())
                            .apply {
                                if (input.displayName.isNotBlank()) put("displayName", input.displayName.trim())
                                if (input.presetId != null) put("presetId", input.presetId)
                            }
                    }
                }
                configured.put(source)
            }
            val config = JSONObject().put("configuredInApp", true).put("sources", configured)
            previous?.optString("month")?.takeIf { it.isNotBlank() }?.let { config.put("month", it) }
            stored.replaceJson(config)
        }
    }

    internal fun saveSlot(slot: Int, url: String, name: String, displayName: String, presetId: String?) {
        val trimmedUrl = url.trim()
        val trimmedName = name.trim()
        require(trimmedName.length <= MAX_NAME_LENGTH)
        require(trimmedUrl.isEmpty() || (isSharePointLink(trimmedUrl) && trimmedName.isNotEmpty()))
        updateSlot(slot) { old ->
            if (trimmedUrl.isEmpty()) return@updateSlot null
            val oldPresetId = old?.optString("presetId")?.takeIf { it.isNotBlank() }
            val presetChanged = old == null || oldPresetId != presetId
            val source = if (old?.optString("shareUrl") == trimmedUrl) JSONObject(old.toString()) else {
                JSONObject()
                    .put("shareUrl", trimmedUrl)
                    .put("cacheScope", sha256(trimmedUrl.encodeToByteArray()))
                    .put("breaks", old?.optJSONObject("breaks") ?: JSONObject())
                    .put("times", old?.optJSONObject("times") ?: JSONObject())
            }
            if (presetChanged) {
                source.put("combined", PresetRegistry.find(presetId)?.allowCombinedCodes ?: true)
            } else if (old.has("combined")) {
                source.put("combined", old.optBoolean("combined"))
            }
            source.put("name", trimmedName)
            if (displayName.isBlank()) source.remove("displayName") else source.put("displayName", displayName.trim())
            if (presetId == null) source.remove("presetId") else source.put("presetId", presetId)
            source
        }
    }

    internal fun clearSlot(slot: Int) = updateSlot(slot) { null }

    private fun updateSlot(slot: Int, update: (JSONObject?) -> JSONObject?) = synchronized(persistenceLock) {
        require(slot in 1..MAX_WORKPLACES)
        val config = currentConfig() ?: JSONObject()
        val sources = config.optJSONArray("sources") ?: JSONArray()
        val updated = update(sources.optJSONObject(slot - 1))
        if (updated == null && sources.isNull(slot - 1) &&
            (slot <= 2 || slot <= sources.length())) return@synchronized

        while (sources.length() < maxOf(2, slot)) sources.put(JSONObject.NULL)
        sources.put(slot - 1, updated ?: JSONObject.NULL)
        // Keep removed slots in the array so their source IDs stay reserved.
        config.put("sources", sources).put("configuredInApp", true)
        stored.replaceJson(config)
    }

    fun defaults(): Settings = synchronized(persistenceLock) {
        val config = currentConfig() ?: return@synchronized Settings()
        val sources = config.getJSONArray("sources")
        val month = config.optString("month").takeIf { it.isNotBlank() }?.let(YearMonth::parse)
        val extraNames = linkedMapOf<Int, String>()
        val extraPlaces = linkedMapOf<Int, PlacePreference>()
        for (i in 1..maxOf(2, sources.length())) {
            val obj = sources.optJSONObject(i - 1)
            val nm = obj?.optString("name").orEmpty()
            if (i >= 3 && nm.isNotBlank()) extraNames[i] = nm
            if (obj != null && (i >= 3 || obj.optString("presetId").isNotBlank() || obj.optString("displayName").isNotBlank())) {
                val presetId = obj.optString("presetId").takeIf { it.isNotBlank() }
                val preset = PresetRegistry.find(presetId)
                val displayName = obj.optString("displayName").ifBlank { preset?.displayName.orEmpty() }
                extraPlaces[i] = PlacePreference(
                    name = displayName,
                    palette = (i - 1) % paletteNames.size,
                    exactName = nm,
                    presetId = presetId,
                    calendarPolicy = preset?.calendarPolicy ?: OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
                )
            }
        }
        val personal = if (extraPlaces.isNotEmpty()) {
            PersonalState(places = PersonalState().places + extraPlaces)
        } else null
        val settings = Settings(
            name1 = sources.optJSONObject(0)?.optString("name").orEmpty(),
            name2 = sources.optJSONObject(1)?.optString("name").orEmpty(),
            personal = personal,
            namesBySlot = extraNames,
        )
        if (month == null) settings else settings.copy(month = month)
    }

    fun source(i: Int): JSONObject? = synchronized(persistenceLock) {
        if (i < 1) return@synchronized null
        currentConfig()?.optJSONArray("sources")?.optJSONObject(i - 1)
    }

    fun hasConfiguration(): Boolean = synchronized(persistenceLock) { currentConfig() != null }

    private companion object {
        val persistenceLock = Any()
    }
}

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private fun officialSeed(context: Context, i: Int, data: JSONObject): File = File(context.filesDir, "official-$i-${data.getString("sha256").take(12)}.xlsx")

private fun File.replaceJson(value: JSONObject) {
    val pending = File.createTempFile("entreturnos-", ".pending", parentFile)
    try {
        pending.outputStream().use { output -> output.write(value.toString().encodeToByteArray()); output.fd.sync() }
        // Fail closed rather than truncating the committed file.
        java.nio.file.Files.move(pending.toPath(), toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    } finally { pending.delete() }
}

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

private fun decodeExtraNames(raw: String?): Map<Int, String> {
    if (raw.isNullOrBlank()) return emptyMap()
    return runCatching {
        val obj = JSONObject(raw)
        obj.keys().asSequence().mapNotNull { k ->
            val slot = k.toIntOrNull()?.takeIf { it >= 3 } ?: return@mapNotNull null
            val v = obj.optString(k).trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            slot to v
        }.toMap()
    }.getOrDefault(emptyMap())
}

private fun encodeExtraNames(map: Map<Int, String>): String {
    val obj = JSONObject()
    map.filterKeys { it >= 3 }.filterValues { it.isNotBlank() }.toSortedMap().forEach { (k, v) -> obj.put(k.toString(), v.trim()) }
    return obj.toString()
}

class Preferences(private val context: Context) {
    private val inputs = PersonalInputs(context)
    private val n1 = stringPreferencesKey("name1")
    private val n2 = stringPreferencesKey("name2")
    private val extraNamesKey = stringPreferencesKey("extra-names-v1")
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
    val flow: Flow<Settings> = withSources(flowOf(Unit)).map { it.first }.distinctUntilChanged()
    internal fun <T> withSources(changes: Flow<T>): Flow<Pair<Settings, T>> = combine(context.settings.data, changes) { p, change ->
        val defaults = inputs.defaults()
        val settings = if (p[schema] != 2) defaults else {
            val decoded = decodePersonal(p[personal], p[r1] ?: 1600, p[r2] ?: 1600)
            val savedExtra = decodeExtraNames(p[extraNamesKey])
            val mergedExtra = defaults.namesBySlot + savedExtra
            // Merge any extra slots (>2) defined in configured sources without overwriting user overrides.
            val mergedPlaces = LinkedHashMap(decoded.places)
            defaults.personal?.places?.forEach { (slot, place) ->
                if (slot !in mergedPlaces) mergedPlaces[slot] = place
            }
            Settings(
                name1 = p[n1]?.takeIf { it.isNotBlank() } ?: defaults.name1,
                name2 = p[n2]?.takeIf { it.isNotBlank() } ?: defaults.name2,
                month = runCatching { YearMonth.parse(p[month]) }.getOrDefault(defaults.month),
                scenario = runCatching { DemoScenario.valueOf(p[scenario] ?: "STANDARD") }.getOrDefault(DemoScenario.STANDARD),
                rate1Cents = p[r1] ?: 1600,
                rate2Cents = p[r2] ?: 1600,
                personal = decoded.copy(places = mergedPlaces),
                namesBySlot = mergedExtra,
            )
        }
        settings to change
    }.distinctUntilChanged().flowOn(Dispatchers.IO)
    suspend fun setAppearance(value: AppAppearance) {
        context.settings.edit { it[appearanceKey] = value.name }
    }
    private suspend fun edit(action: (MutablePreferences) -> Unit) {
        context.settings.edit {
            if (it[schema] != 2) {
                val defaults = inputs.defaults()
                it[n1] = defaults.name1; it[n2] = defaults.name2; it[month] = defaults.month.toString()
                it[scenario] = "STANDARD"; it[r1] = 1600; it[r2] = 1600; it[schema] = 2
                if (defaults.namesBySlot.isNotEmpty()) it[extraNamesKey] = encodeExtraNames(defaults.namesBySlot)
                defaults.personal?.let { p -> it[personal] = encodePersonal(p) }
            }
            action(it)
        }
    }
    suspend fun names(a: String, b: String) {
        val ta = a.trim(); val tb = b.trim()
        require((ta.isNotBlank() || tb.isNotBlank()) && ta.length <= MAX_NAME_LENGTH && tb.length <= MAX_NAME_LENGTH)
        edit { it[n1] = ta; it[n2] = tb }
    }
    suspend fun nameForSlot(slot: Int, value: String) {
        val trimmed = value.trim()
        require(slot in 1..MAX_WORKPLACES && trimmed.isNotBlank() && trimmed.length <= MAX_NAME_LENGTH)
        edit { p ->
            val current = state(p)
            val existing = current.places[slot] ?: PlacePreference(palette = (slot - 1) % paletteNames.size)
            val updatedPlace = existing.copy(exactName = trimmed).also(::validatePlace)
            when (slot) {
                1 -> p[n1] = trimmed
                2 -> p[n2] = trimmed
                else -> {
                    val map = decodeExtraNames(p[extraNamesKey]).toMutableMap()
                    map[slot] = trimmed
                    p[extraNamesKey] = encodeExtraNames(map)
                }
            }
            p[personal] = encodePersonal(current.copy(places = current.places + (slot to updatedPlace)))
        }
    }
    internal suspend fun saveWorkplace(slot: Int, preference: PlacePreference, exactName: String) {
        require(slot in 1..MAX_WORKPLACES)
        val name = exactName.trim()
        val updated = preference.copy(name = preference.name.trim(), exactName = name).also(::validatePlace)
        edit { p ->
            when (slot) {
                1 -> p[n1] = name
                2 -> p[n2] = name
                else -> {
                    val names = decodeExtraNames(p[extraNamesKey])
                    val next = if (name.isBlank()) names - slot else names + (slot to name)
                    if (next.isEmpty()) p.remove(extraNamesKey) else p[extraNamesKey] = encodeExtraNames(next)
                }
            }
            val current = state(p)
            p[personal] = encodePersonal(current.copy(places = current.places + (slot to updated)))
        }
    }
    suspend fun addPlace(displayName: String = "", presetId: String? = null, exactName: String = ""): Int {
        val preset = PresetRegistry.find(presetId)
        require((presetId == null || preset != null) && exactName.trim().length <= MAX_NAME_LENGTH)
        var createdSlot = 3

        edit(action = { p ->
            val current = state(p)
            createdSlot = (current.places.keys.maxOrNull() ?: 2) + 1
            require(createdSlot <= MAX_WORKPLACES)
            val finalName = displayName.trim().ifBlank { preset?.displayName.orEmpty() }
            val place = PlacePreference(
                enabled = true,
                name = finalName,
                palette = (createdSlot - 1) % paletteNames.size,
                exactName = exactName.trim(),
                presetId = presetId,
                calendarPolicy = preset?.calendarPolicy ?: OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
            ).also(::validatePlace)
            p[personal] = encodePersonal(current.copy(places = current.places + (createdSlot to place)))
            if (exactName.isNotBlank()) {
                val map = decodeExtraNames(p[extraNamesKey]).toMutableMap()
                map[createdSlot] = exactName.trim()
                p[extraNamesKey] = encodeExtraNames(map)
            }
        })
        return createdSlot
    }
    internal suspend fun syncConfiguredSources(sources: List<ScheduleSourceInput>) {
        require(sources.size <= MAX_WORKPLACES)
        edit { p ->
            val current = state(p)
            val updatedPlaces = LinkedHashMap(current.places)
            val extraMap = decodeExtraNames(p[extraNamesKey]).toMutableMap()
            sources.forEachIndexed { idx, input ->
                val slot = idx + 1
                val trimmedName = input.name.trim()
                require(trimmedName.length <= MAX_NAME_LENGTH)
                if (trimmedName.isNotBlank()) {
                    when (slot) {
                        1 -> if (p[n1].isNullOrBlank()) p[n1] = trimmedName
                        2 -> if (p[n2].isNullOrBlank()) p[n2] = trimmedName
                        else -> extraMap[slot] = trimmedName
                    }
                }
                val preset = PresetRegistry.find(input.presetId)
                val existing = updatedPlaces[slot]
                if (existing == null) {
                    updatedPlaces[slot] = PlacePreference(
                        enabled = true,
                        name = input.displayName.trim().ifBlank { preset?.displayName.orEmpty() },
                        palette = (slot - 1) % paletteNames.size,
                        exactName = trimmedName,
                        presetId = input.presetId,
                        calendarPolicy = preset?.calendarPolicy ?: OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
                    ).also(::validatePlace)
                } else {
                    val presetChanged = existing.presetId != input.presetId
                    updatedPlaces[slot] = existing.copy(
                        name = existing.name.ifBlank { input.displayName.trim().ifBlank { preset?.displayName.orEmpty() } },
                        exactName = trimmedName.ifBlank { existing.exactName },
                        presetId = input.presetId,
                        calendarPolicy = when {
                            presetChanged && preset != null -> preset.calendarPolicy
                            presetChanged && input.presetId == null -> OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS
                            else -> existing.calendarPolicy
                        },
                    ).also(::validatePlace)
                }
            }
            if (extraMap.isNotEmpty()) p[extraNamesKey] = encodeExtraNames(extraMap)
            p[personal] = encodePersonal(current.copy(places = updatedPlaces))
        }
    }
    suspend fun month(value: YearMonth) { edit { it[month] = value.toString() } }
    private fun state(p: MutablePreferences) = decodePersonal(p[personal], p[r1] ?: 1600, p[r2] ?: 1600)
    suspend fun rates(a: Long, b: Long) {
        require(a in 0..999999 && b in 0..999999)
        edit { p -> val current = state(p); p[r1] = a; p[r2] = b
            p[personal] = encodePersonal(current.copy(places = current.places + mapOf(
                1 to current.place("source-1").copy(rates = listOf(RatePoint(RATE_BEGIN, a))),
                2 to current.place("source-2").copy(rates = listOf(RatePoint(RATE_BEGIN, b))),
            ))) }
    }
    suspend fun place(id: Int, value: PlacePreference) {
        require(id in 1..MAX_WORKPLACES); validatePlace(value)
        edit { p -> val current = state(p); p[personal] = encodePersonal(current.copy(places = current.places + (id to value))) }
    }
    suspend fun removePlace(id: Int) {
        require(id in 3..MAX_WORKPLACES)
        edit { p ->
            val current = state(p)
            val remaining = (current.places - id).ifEmpty { PersonalState().places }
            p[personal] = encodePersonal(current.copy(places = remaining))
            val map = decodeExtraNames(p[extraNamesKey]).toMutableMap()
            map.remove(id)
            if (map.isEmpty()) p.remove(extraNamesKey) else p[extraNamesKey] = encodeExtraNames(map)
        }
    }
    suspend fun price(id: Int?, cents: Long, from: LocalDate?, inherit: Boolean) {
        require(cents in 0..999999 && (id == null || id in 1..MAX_WORKPLACES) && (id != null || !inherit))
        edit { p -> val current = state(p)
            val next = if (id == null) current.copy(globalRates = changeRate(current.globalRates, cents, from)) else {
                val place = current.places[id] ?: PlacePreference(palette = (id - 1) % paletteNames.size)
                val points = if (inherit && from == null) null else changeRate(place.rates ?: listOf(RatePoint(RATE_BEGIN, -1)), if (inherit) -1 else cents, from)
                current.copy(places = current.places + (id to place.copy(rates = points)))
            }
            p[personal] = encodePersonal(next)
        }
    }
    suspend fun shiftEdit(shift: Shift, settings: Settings, value: ShiftEdit) {
        validateEdit(value)
        require(value.group == shiftGroup(shift, settings) && value.stableId == shift.stableId)
        val slot = sourceSlot(shift.sourceId) ?: if (shift.sourceId.endsWith("1")) 1 else 2
        edit { p ->
            val current = state(p)
            val savedExtra = decodeExtraNames(p[extraNamesKey])
            val currentName = when (slot) {
                1 -> p[n1] ?: ""
                2 -> p[n2] ?: ""
                else -> savedExtra[slot] ?: current.places[slot]?.exactName ?: ""
            }
            require(normalizeName(currentName) == normalizeName(settings.nameForSlot(slot)))
            current.edits.firstOrNull { it.id == value.id }?.let { require(it.group == value.group || editSource(it, settings) == shift.sourceId) }
            p[personal] = encodePersonal(current.copy(edits = current.edits.filterNot { it.id == value.id } + (if (value.meaningful) listOf(value) else emptyList())))
        }
    }
    suspend fun demo(value: DemoScenario) {
        require(value != DemoScenario.CUSTOM)
        edit {
            val defaults = inputs.defaults()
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
fun label(id: String) = when (id) {
    "source-1" -> "Alhandra"
    "source-2" -> "Forte da Casa"
    "demo-1" -> "Local A"
    "demo-2" -> "Local B"
    "demo-3" -> "Local C"
    else -> sourceSlot(id)?.let { "Local $it" } ?: "Local B"
}
fun hours(minutes: Long) = "${minutes / 60} h ${minutes % 60} min"
fun acceptedMinutes(shifts: List<Shift>): Long? = if (shifts.any { it.workedMinutes == null }) null else shifts.sumOf { it.workedMinutes!! }

class LocalRepository(private val context: Context,
    private val downloader: OfficialDownloader = HttpsOfficialDownloader(),
    sourceInput: ((Int) -> JSONObject?)? = null) {
    private val personalInputs = PersonalInputs(context)
    private val customInput = sourceInput != null
    private val sourceInput = sourceInput ?: personalInputs::source
    private val locks = ConcurrentHashMap<Int, Mutex>()
    private val guards = ConcurrentHashMap<Int, Any>()
    private val storageFailures = ConcurrentHashMap<Int, Long>()
    private fun lockFor(i: Int): Mutex = locks.computeIfAbsent(i) { Mutex() }
    private fun guardFor(i: Int): Any = guards.computeIfAbsent(i) { Any() }

    private fun candidateSlots(settings: Settings): List<Int> {
        if (settings.synthetic) return listOf(1, 2)
        val configuredMax = configuredSlotCount()
        return ((1..configuredMax).toSet() + settings.placeSlots()).sorted()
    }

    private fun stateFile(i: Int, data: JSONObject): File {
        val scope = data.optString("cacheScope").takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
        return File(context.filesDir, if (scope == null) "sync-$i.json" else "sync-$i-$scope.json")
    }
    private fun metadata(i: Int, data: JSONObject): JSONObject = synchronized(guardFor(i)) {
        try { JSONObject(stateFile(i, data).readText()) } catch (_: FileNotFoundException) { JSONObject() }
    }
    private fun store(i: Int, data: JSONObject, value: JSONObject) = synchronized(guardFor(i)) {
        stateFile(i, data).replaceJson(value)
    }
    private fun isPdfFile(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() < 5) return false
        val header = ByteArray(5)
        file.inputStream().use { it.read(header) == 5 && String(header, Charsets.ISO_8859_1) == "%PDF-" }
    }.getOrDefault(false)

    private fun parseScheduleFile(file: File, cfg: SourceConfig): ParseResult =
        if (isPdfFile(file)) SisqualPdfParser().parse(file.toPath(), cfg)
        else ScheduleParser().parse(file.toPath(), cfg)

    private fun isUnreadableResult(result: ParseResult): Boolean =
        result.warnings.any { it.code in setOf("UNREADABLE_XLSX", "UNREADABLE_PDF", "PDF_REQUIRES_VISUAL_IMPORT") }

    private fun config(i: Int, settings: Settings, data: JSONObject?): SourceConfig {
        val id = if (data == null) "demo-$i" else "source-$i"
        val exactName = settings.nameForSlot(i).ifBlank { data?.optString("name").orEmpty() }
        val breaks = data?.optJSONObject("breaks")?.let { obj -> obj.keys().asSequence().associateWith { obj.getInt(it) } }
            ?: if (data == null) mapOf("A" to 0, "B" to 0) else emptyMap()
        val times = data?.optJSONObject("times")?.let { obj ->
            obj.keys().asSequence().associateWith {
                val parts = obj.getString(it).split('/')
                ConfirmedTimes(LocalTime.parse(parts[0]), LocalTime.parse(parts[1]))
            }
        } ?: emptyMap()
        // Single effective preset source: PlacePreference.presetId wins when personal state exists (including null = clear).
        val presetId = if (settings.personal != null) settings.place(id).presetId
        else data?.optString("presetId")?.takeIf { it.isNotBlank() }
        val preset = PresetRegistry.find(presetId)
        if (preset != null) {
            val allowCombined = if (data != null && data.has("combined") && data.optString("presetId") == presetId) {
                data.getBoolean("combined")
            } else {
                preset.allowCombinedCodes
            }
            return preset.toSourceConfig(
                sourceId = id,
                personKey = APP_PERSON_KEY,
                exactName = exactName,
                unpaidBreakByCode = breaks,
                confirmedTimesByCode = times,
            ).copy(allowCombinedCodes = allowCombined, defaultUnpaidBreakMinutes = settings.place(id).unpaidBreakMinutes)
        }
        return SourceConfig(
            sourceId = id,
            personKey = APP_PERSON_KEY,
            exactName = exactName,
            allowCombinedCodes = data?.optBoolean("combined", false) ?: true,
            unpaidBreakByCode = breaks,
            confirmedTimesByCode = times,
            defaultUnpaidBreakMinutes = settings.place(id).unpaidBreakMinutes,
        )
    }
    private fun demoSeed(i: Int): File = synchronized(guardFor(i)) {
        val asset = "demo-$i.xlsx"
        val file = File(context.filesDir, asset)
        if (!file.exists()) context.assets.open(asset).use { it.writeAtomicallyTo(file) }
        file
    }
    private fun cached(i: Int, data: JSONObject?, meta: JSONObject): File? = when {
        meta.has("file") -> File(context.filesDir, meta.getString("file"))
        data == null -> demoSeed(i)
        data.has("sha256") -> officialSeed(context, i, data).takeIf(File::isFile)
        else -> null
    }
    private fun JSONObject.time(key: String): Long? = if (has(key)) getLong(key) else null

    fun hasOnlineSources(): Boolean {
        val count = configuredSlotCount()
        return (1..count).any { sourceInput(it)?.optString("shareUrl")?.isNotBlank() == true }
    }

    internal fun configuredSlotCount(): Int = if (customInput) 2 else personalInputs.sourceCount()

    internal suspend fun sourceLinks(minCount: Int = 2): List<String> = withContext(Dispatchers.IO) {
        val count = maxOf(minCount, configuredSlotCount())
        (1..count).map { sourceInput(it)?.optString("shareUrl").orEmpty() }
    }

    internal suspend fun backupConfig(): String? = withContext(Dispatchers.IO) { personalInputs.backupConfig() }

    internal suspend fun restoreConfig(raw: String?) = withContext(Dispatchers.IO) { personalInputs.restoreConfig(raw) }

    internal suspend fun configureSources(sources: List<ScheduleSourceInput>) = withContext(Dispatchers.IO) {
        personalInputs.save(sources)
        storageFailures.clear()
    }

    internal suspend fun saveWorkplaceSlot(slot: Int, draft: WorkplaceDraft) = withContext(Dispatchers.IO) {
        personalInputs.saveSlot(slot, draft.link, draft.exactName, draft.preference.name, draft.preference.presetId)
        storageFailures.remove(slot)
        Unit
    }

    internal suspend fun clearWorkplaceSlot(slot: Int) = withContext(Dispatchers.IO) {
        require(slot in 3..MAX_WORKPLACES)
        personalInputs.clearSlot(slot)
        storageFailures.remove(slot)
        Unit
    }

    internal suspend fun personLabels(slot: Int): List<String> = withContext(Dispatchers.IO) {
        try {
            val data = sourceInput(slot) ?: return@withContext emptyList()
            val file = cached(slot, data, metadata(slot, data)) ?: return@withContext emptyList()
            escala.listPersonLabels(file.toPath())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Sources run independently. Only a fully read candidate (.xlsx or .xlsb) can change the atomic pointer. */
    suspend fun refresh(settings: Settings, changed: () -> Unit = {}) = coroutineScope {
        if (settings.synthetic || settings.scenario == DemoScenario.READ_ERROR) return@coroutineScope
        candidateSlots(settings).map { i -> async(Dispatchers.IO) {
          if (!settings.enabled("source-$i")) return@async
          try {
            val data = sourceInput(i) ?: return@async
            val url = data.optString("shareUrl").takeIf { it.isNotBlank() } ?: return@async
            lockFor(i).withLock {
                storageFailures.remove(i)
                val meta = metadata(i, data)
                val pending = File.createTempFile("incoming-$i-", ".xlsx", context.cacheDir)
                try {
                    meta.put("attempt", System.currentTimeMillis()).put("error", "interrupted")
                    store(i, data, meta); changed()
                    val current = cached(i, data, meta)
                    val cfg = config(i, settings, data)
                    val readable = current?.isFile == true && !isUnreadableResult(parseScheduleFile(current, cfg))
                    val validators = if (readable && meta.has("validatorUrl")) Validators(meta.getString("validatorUrl"), meta.optString("etag").takeIf { it.isNotEmpty() }, meta.optString("modified").takeIf { it.isNotEmpty() }) else null
                    val response = downloader.fetch(url, pending, validators)
                    currentCoroutineContext().ensureActive()
                    val now = System.currentTimeMillis()
                    if (!response.unchanged) {
                        val isPdf = isPdfFile(pending)
                        if (!isPdf) {
                            java.util.zip.ZipFile(pending).use { zip ->
                                if (!isSupportedSpreadsheetZip(zip)) throw FetchFailure("invalid")
                            }
                        }
                        val parsed = parseScheduleFile(pending, cfg)
                        if (isUnreadableResult(parsed)) throw FetchFailure("invalid")
                        // Personal warnings and removed shifts are published from the new copy, even if empty.
                        currentCoroutineContext().ensureActive()
                        val hash = sha256(pending.readBytes())
                        val ext = if (isPdf) "pdf" else "xlsx"
                        val target = File(context.filesDir, "online-$i-$hash.$ext")
                        java.nio.file.Files.move(pending.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        meta.put("file", target.name).put("cachedAt", target.lastModified()).put("downloadedAt", now)
                    } else if (!readable || validators == null) throw FetchFailure("invalid304")
                    meta.put("success", now).remove("error")
                    meta.put("validatorUrl", response.validators.url)
                    meta.put("etag", response.validators.etag ?: "").put("modified", response.validators.modified ?: "")
                    store(i, data, meta)
                } catch (e: CancellationException) {
                    // A process death retains "interrupted"; explicit cancellation records it immediately.
                    meta.put("error", "cancelled"); store(i, data, meta); throw e
                } catch (e: Exception) {
                    // Reload committed metadata: a candidate must never leak into a failure state.
                    val previous = metadata(i, data)
                    previous.put("error", when (e) { is FetchFailure -> e.reason; is java.net.SocketTimeoutException -> "timeout"; is java.util.zip.ZipException -> "invalid"; else -> "network" })
                    store(i, data, previous)
                } finally { pending.delete(); changed() }
            }
          } catch (e: CancellationException) { throw e }
          catch (_: Exception) { storageFailures[i] = System.currentTimeMillis(); changed() }
        } }.awaitAll()
    }

    suspend fun load(settings: Settings): Snapshot = withContext(Dispatchers.IO) {
        personalInputs.persistPackaged()
        if (settings.scenario == DemoScenario.READ_ERROR) throw DemoReadException()
        val enabled = candidateSlots(settings).filter { settings.enabled("source-$it") }
        val official = if (settings.synthetic) emptyMap() else enabled.mapNotNull { i -> sourceInput(i)?.let { i to it } }.toMap()
        if (!settings.synthetic && enabled.isNotEmpty() && official.isEmpty() && !personalInputs.hasConfiguration()) throw OfficialDataMissingException()
        val indices = if (settings.synthetic) enabled else official.keys.sorted()
        val sources = indices.map { i ->
            val data = official[i]
            val id = if (settings.synthetic) "demo-$i" else "source-$i"
            val meta = if (data == null) JSONObject() else try { metadata(i, data) } catch (_: Exception) { storageFailures[i] = System.currentTimeMillis(); JSONObject() }
            var cachedAt = 0L
            val result = try {
                val file = cached(i, data, meta)
                if (file == null) ParseResult(emptyList(), emptyList(), 0, 0) else {
                    if (file.isFile) cachedAt = meta.time("cachedAt") ?: file.lastModified()
                    parseScheduleFile(file, config(i, settings, data))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { ParseResult(emptyList(), listOf(ParseWarning(id, null, null, "UNREADABLE_XLSX", APP_PERSON_KEY)), 0, 0) }
            SourceData(id, result, cachedAt, meta.time("downloadedAt") ?: data?.time("downloadedAt"),
                storageFailures[i] ?: meta.time("attempt"), meta.time("success"),
                if (storageFailures.containsKey(i)) "storage" else meta.optString("error").takeIf { it.isNotEmpty() && !(it == "interrupted" && lockFor(i).isLocked) },
                meta.optString("file").takeIf { it.isNotBlank() } ?: if (data == null) "demo-$i" else data.optString("sha256").takeIf { it.isNotBlank() })
        }
        Snapshot(sources)
    }
}
