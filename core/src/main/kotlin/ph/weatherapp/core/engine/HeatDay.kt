package ph.weatherapp.core.engine

import ph.weatherapp.core.model.HeatIndexLevel
import ph.weatherapp.core.model.SourceForecast
import ph.weatherapp.core.pagasa.HeatIndexForecast
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.math.roundToInt

/**
 * The day's heat index, for the heat card: peak, its PAGASA category, and the hours at that
 * category. PAGASA iHeatMAP is the primary source (today and the following days of the same
 * issuance, so the numbers match the CDRRMO advisory). Only when PAGASA has nothing for the day is
 * it estimated from ECMWF and Meteoblue (median, hour by hour, 6 AM to 6 PM); the other models
 * are used only if neither of those is available.
 */
data class HeatDay(
    val date: LocalDate,
    val peakC: Int,
    val level: HeatIndexLevel?,          // null = not hazardous (below 27°C)
    val peakHour: Int?,
    val topFrom: Int?,                   // first and last hour at the peak's category
    val topTo: Int?,
    val fromPagasa: Boolean,
    /** The iHeatMAP issuance used (shown on the card, same as the advisory infographic). */
    val issuanceDate: LocalDate? = null,
    val issuanceTime: String? = null,
    /** Model ids behind an estimate (when not from PAGASA). */
    val modelSources: List<String> = emptyList(),
)

object HeatDays {

    /** Today's heat until 6 PM; after that, tomorrow's. */
    fun forecast(now: ZonedDateTime, pagasa: HeatIndexForecast?, sources: List<SourceForecast>): HeatDay? {
        val date = if (now.hour < 18) now.toLocalDate() else now.toLocalDate().plusDays(1)
        val fromPagasa = pagasa?.hourlyFor(date).orEmpty()
        val (hourly, models) = if (fromPagasa.isNotEmpty()) fromPagasa to emptyList() else modelHourly(date, sources)
        if (hourly.isEmpty()) return null
        val (peakHour, peak) = hourly.maxByOrNull { it.value }!!.toPair()
        val level = HeatIndex.level(peak)
        val top = hourly.filterValues { HeatIndex.level(it) == level }.keys.sorted()
        return HeatDay(
            date, peak, level, peakHour, top.firstOrNull(), top.lastOrNull(),
            fromPagasa = fromPagasa.isNotEmpty(),
            issuanceDate = pagasa?.issuanceDate.takeIf { fromPagasa.isNotEmpty() },
            issuanceTime = pagasa?.issuanceTime.takeIf { fromPagasa.isNotEmpty() },
            modelSources = models,
        )
    }

    /** Fallback: ECMWF + Meteoblue; other models only if neither has data for the day. */
    private fun modelHourly(date: LocalDate, sources: List<SourceForecast>): Pair<Map<Int, Int>, List<String>> {
        val primary = sources.filter { SourcePriority.isPrimary(it.sourceId) }
        hourlyFrom(date, primary).takeIf { it.first.isNotEmpty() }?.let { return it }
        return hourlyFrom(date, sources.filterNot { SourcePriority.isPrimary(it.sourceId) })
    }

    private fun hourlyFrom(date: LocalDate, sources: List<SourceForecast>): Pair<Map<Int, Int>, List<String>> {
        val byHour = sortedMapOf<Int, MutableList<Double>>()
        val used = linkedSetOf<String>()
        for (s in sources) for (p in s.points) {
            val t = p.time.withZoneSameInstant(MANILA)
            if (t.toLocalDate() != date || t.hour !in 6..18) continue
            val c = p.tempC ?: continue
            val rh = p.humidityPct ?: continue
            byHour.getOrPut(t.hour) { mutableListOf() } += HeatIndex.celsius(c, rh)
            used += s.sourceId
        }
        val hourly = byHour.mapValues { (_, v) -> Consolidator.median(v)!!.roundToInt() }
        return hourly to used.toList()
    }
}
