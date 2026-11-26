package escala

import java.nio.file.*
import java.time.*
import java.util.Properties

/** Explicit local-only export. Never invoked by the generic Android build. */
fun main(args: Array<String>) {
    require(args.size == 1)
    val privateDir = Paths.get(args[0])
    val output = privateDir.resolve("android-bootstrap"); Files.createDirectories(output)
    fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""
    val months = mutableSetOf<YearMonth>()
    val sources = (1..2).map { i ->
        val name = Files.readString(privateDir.resolve("parser-person-$i.txt")).trim().removePrefix("\uFEFF")
        val policy = Properties().apply { Files.newBufferedReader(privateDir.resolve("parser-policy-$i.properties")).use { load(it) } }
        val breaks = policy.stringPropertyNames().filter { it.startsWith("break.") }.associate { it.removePrefix("break.") to policy.getProperty(it).toInt() }
        val times = policy.stringPropertyNames().filter { it.startsWith("start.") }.associate {
            val code = it.removePrefix("start."); code to ConfirmedTimes(LocalTime.parse(policy.getProperty(it)), LocalTime.parse(policy.getProperty("end.$code")))
        }
        val file = privateDir.resolve("source-$i.xlsx")
        val result = ScheduleParser().parse(file, SourceConfig("source-$i", "local-person", name,
            allowCombinedCodes = policy.getProperty("allowCombinedCodes").toBooleanStrict(), unpaidBreakByCode = breaks, confirmedTimesByCode = times))
        require(result.shifts.isNotEmpty() && result.warnings.none { it.code == "UNREADABLE_XLSX" })
        months += result.shifts.map { YearMonth.from(it.localDate) }
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)).joinToString("") { "%02x".format(it) }
        Files.copy(file, output.resolve("official-$i.xlsx"), StandardCopyOption.REPLACE_EXISTING)
        """{"name":${quote(name)},"sha256":${quote(hash)},"downloadedAt":${Files.getLastModifiedTime(file).toMillis()},"combined":${policy.getProperty("allowCombinedCodes")},"breaks":{${breaks.entries.joinToString(",") { quote(it.key)+":"+it.value }}},"times":{${times.entries.joinToString(",") { quote(it.key)+":"+quote(it.value.start.toString()+"/"+it.value.end) }}}}"""
    }
    val now = YearMonth.now(ZoneId.of("Europe/Lisbon"))
    val selected = if (now in months) now else months.filter { it <= now }.maxOrNull() ?: months.max()
    Files.writeString(output.resolve("bootstrap.json"), """{"version":1,"month":${quote(selected.toString())},"sources":[${sources.joinToString(",") }]}""")
    println("Prepared private Android inputs: two official files; names and policy values not logged")
}
