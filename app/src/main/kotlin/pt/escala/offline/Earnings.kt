package pt.escala.offline

import escala.Shift
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

fun parseRateCents(input: String): Long? = runCatching {
    val text = input.trim().replace(',', '.')
    require(Regex("[0-9]{1,4}(\\.[0-9]{1,2})?").matches(text))
    BigDecimal(text).movePointRight(2).longValueExact().also { require(it in 0..999999) }
}.getOrNull()
fun rateInput(cents: Long) = BigDecimal.valueOf(cents, 2).toPlainString().replace('.', ',')
fun euros(amount: BigDecimal): String = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-PT")).format(amount)
fun earnings(minutes: Long?, rateCents: Long): BigDecimal? = minutes?.let {
    require(it >= 0 && rateCents >= 0)
    BigDecimal.valueOf(it).multiply(BigDecimal.valueOf(rateCents, 2)).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP)
}
/** Each source's monthly subtotal is rounded once; the grand total sums those subtotals. */
fun monthlyEarnings(shifts: List<Shift>, settings: Settings): BigDecimal? {
    if (acceptedMinutes(shifts) == null) return null
    return shifts.groupBy { it.sourceId }.entries.fold(BigDecimal.ZERO.setScale(2)) { total, (id, source) -> total + earnings(acceptedMinutes(source), settings.rate(id))!! }
}

/** Cumulative rounding per location makes displayed day amounts sum to the monthly subtotal. */
fun dailyEarnings(shifts: List<Shift>, settings: Settings): Map<java.time.LocalDate, BigDecimal?> {
    val contributions = mutableMapOf<java.time.LocalDate, MutableList<BigDecimal?>>()
    shifts.groupBy { it.sourceId }.forEach { (source, entries) ->
        var minutes = 0L
        var previous = BigDecimal.ZERO.setScale(2)
        val known = acceptedMinutes(entries) != null
        entries.groupBy { it.localDate }.toSortedMap().forEach { (date, day) ->
            val amount = if (!known) earnings(acceptedMinutes(day), settings.rate(source)) else {
                minutes += acceptedMinutes(day)!!
                val cumulative = earnings(minutes, settings.rate(source))!!
                (cumulative - previous).also { previous = cumulative }
            }
            contributions.getOrPut(date) { mutableListOf() }.add(amount)
        }
    }
    return contributions.mapValues { (_, amounts) -> if (amounts.any { it == null }) null else amounts.fold(BigDecimal.ZERO.setScale(2)) { total, amount -> total + amount!! } }
}
