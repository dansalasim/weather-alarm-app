package ph.weatherapp.core

import ph.weatherapp.core.engine.*
import ph.weatherapp.core.model.*
import ph.weatherapp.core.premium.Entitlements
import java.time.ZonedDateTime

// Plain checks you can run without JUnit. In Android Studio, move these into JUnit tests.

private var failures = 0
private fun check(name: String, ok: Boolean) {
    println((if (ok) "PASS  " else "FAIL  ") + name); if (!ok) failures++
}

private fun t(day: Int, hour: Int): ZonedDateTime =
    ZonedDateTime.of(2026, 11, day, hour, 0, 0, 0, MANILA)

/** A source with the same values every hour across 24 hours from 6 PM on Nov 2. */
private fun source(id: String, rain: Int, temp: Double, wind: Double, hum: Int = 75) = SourceForecast(
    id, t(2, 17),
    (0 until 36).map { h ->
        val time = t(2, 18).plusHours(h.toLong())
        HourlyPoint(time, rain, temp + if (time.hour in 11..14) 3 else 0, wind, wind * 1.5, hum)
    },
)

fun main() {
    // --- Windows ---
    val w5am = Windows.current(t(3, 5))
    check("5 AM is in the NIGHT window", w5am.kind == WindowKind.NIGHT && w5am.start == t(2, 18) && w5am.end == t(3, 6))
    check("noon is in the DAY window", Windows.current(t(3, 12)).kind == WindowKind.DAY)
    check("6 PM starts NIGHT", Windows.current(t(3, 18)).let { it.kind == WindowKind.NIGHT && it.start == t(3, 18) })
    val (main5, prev5) = Windows.forAlarm(t(3, 5))
    check("5 AM alarm shows today's DAY first, then tonight", main5.kind == WindowKind.DAY && main5.start == t(3, 6) && prev5.kind == WindowKind.NIGHT)
    val (main21, prev21) = Windows.forAlarm(t(2, 21))
    check("9 PM alarm shows tonight, then tomorrow's DAY", main21.kind == WindowKind.NIGHT && prev21.kind == WindowKind.DAY)

    val day = ForecastWindow(WindowKind.DAY, t(3, 6), t(3, 18))
    val c = Consolidator()

    // --- Agreement ---
    val agree = c.consolidate(day, listOf(source("open-meteo", 60, 31.0, 12.0), source("met-no", 65, 30.0, 14.0), source("owm", 55, 31.0, 10.0)), null)!!
    check("median rain chance = 60", agree.rainChancePct == 60)
    check("sources agree → HIGH confidence", agree.confidence == Confidence.HIGH)
    check("temp range 31–34", agree.tempMinC == 31 && agree.tempMaxC == 34)
    check("heat index computed for daytime", (agree.heatIndexMaxC ?: 0) >= 40)

    // --- Source priority (Nov 2026 rule) ---
    val messy = listOf(source("open-meteo", 10, 30.0, 8.0), source("met-no", 80, 30.0, 8.0), source("owm", 40, 30.0, 8.0))
    val noPagasa = c.consolidate(day, messy, null)!!
    check("sources disagree → LOW confidence", noPagasa.confidence == Confidence.LOW)
    val pagasaLikely = PagasaAdvisory(t(3, 5), t(3, 20), skyCondition = "Cloudy skies with rainshowers and thunderstorms",
        rainLevel = 2, forecastTempMinC = 25, forecastTempMaxC = 33)
    val secondary = c.consolidate(day, messy, pagasaLikely)!!
    check("no ECMWF/Meteoblue → PAGASA (secondary) beats other models: rain 70, temps 25–33",
        secondary.rainChancePct == 70 && secondary.tempMinC == 25 && secondary.tempMaxC == 33 && "pagasa" in secondary.sourcesUsed)
    val primaries = listOf(source("ecmwf", 20, 31.0, 10.0), source("meteoblue", 30, 32.0, 12.0), source("gfs", 90, 28.0, 30.0))
    val prim = c.consolidate(day, primaries, pagasaLikely)!!
    check("ECMWF + Meteoblue primary: rain 25, PAGASA 'likely' and GFS 90 don't change it",
        prim.rainChancePct == 25 && prim.sourcesUsed == listOf("ecmwf", "meteoblue"))
    check("ECMWF + Meteoblue primary: temps and wind from them (32–35°C, 11 km/h)",
        prim.tempMinC == 32 && prim.tempMaxC == 35 && prim.windMaxKph == 11)
    val onlyEcmwf = c.consolidate(day, listOf(source("ecmwf", 50, 30.0, 8.0), source("gfs", 90, 30.0, 8.0)), pagasaLikely)!!
    check("ECMWF alone (no Meteoblue key) still primary", onlyEcmwf.rainChancePct == 50 && onlyEcmwf.sourcesUsed == listOf("ecmwf"))
    // Tropical cyclone: PAGASA prevails even over the primaries, in both directions
    val tcDry = PagasaAdvisory(t(3, 5), t(3, 20), rainLevel = 0, tropicalCyclone = "Tropical Storm Ada",
        forecastTempMinC = 26, forecastTempMaxC = 31)
    val tc = c.consolidate(day, listOf(source("ecmwf", 85, 30.0, 8.0), source("meteoblue", 75, 30.0, 8.0)), tcDry)!!
    check("tropical storm active: PAGASA wording prevails over ECMWF/Meteoblue (rain 20, 26–31°C)",
        tc.rainChancePct == 20 && tc.tempMinC == 26 && tc.tempMaxC == 31 && tc.pagasaOverrides.any { "Tropical Storm Ada" in it })
    val tcWet = c.consolidate(day, primaries, tcDry.copy(rainLevel = 3))!!
    check("typhoon with heavy-rain wording → rain 90 despite models at 25", tcWet.rainChancePct == 90)
    // Heat index: PAGASA first, models only without it
    val heatPagasa = c.consolidate(day, primaries, PagasaAdvisory(t(3, 5), t(3, 20), heatIndexForecastC = 38))!!
    check("heat index: PAGASA iHeatMAP 38 replaces the model estimate", heatPagasa.heatIndexMaxC == 38)

    // --- Warnings always win ---
    val signal2 = PagasaAdvisory(t(3, 0), t(3, 23), tcwsLevel = 2)
    val storm = c.consolidate(day, listOf(source("a", 30, 29.0, 20.0), source("b", 35, 29.0, 22.0)), signal2)!!
    check("Signal No. 2 → rain ≥ 80 and wind ≥ 62", storm.rainChancePct >= 80 && storm.windMaxKph >= 62)
    check("Signal → URGENT recommendation first", Recommender.recommend(storm).first().code == "TCWS")
    val orange = PagasaAdvisory(t(3, 0), t(3, 23), rainfallWarning = RainfallWarning.ORANGE)
    check("Orange rainfall warning → rain ≥ 85 (warnings still set floors)", c.consolidate(day, primaries, orange)!!.rainChancePct >= 85)
    val expired = PagasaAdvisory(t(1, 0), t(1, 12), tcwsLevel = 3)
    check("expired PAGASA advisory is ignored", c.consolidate(day, messy, expired)!!.pagasa == null)

    // --- Recommendations ---
    val recs = Recommender.recommend(agree)
    check("60% rain → small umbrella advice", recs.any { it.code == "UMBRELLA_MAYBE" })
    check("hot day → drink water advice", recs.any { it.code.startsWith("HEAT") })
    val fairNight = c.consolidate(ForecastWindow(WindowKind.NIGHT, t(2, 18), t(3, 6)), listOf(source("a", 5, 25.0, 5.0)), null)!!
    check("clear night → FAIR", Recommender.recommend(fairNight).map { it.code } == listOf("FAIR"))
    check("no heat index at night", fairNight.heatIndexMaxC == null)
    check("only one source → LOW confidence", fairNight.confidence == Confidence.LOW)

    // --- Voice ---
    val en = VoiceScript.build(agree, fairNight, recs, Lang.EN)
    val fil = VoiceScript.build(agree, fairNight, recs, Lang.FIL)
    println("\nVoice (EN): $en\nVoice (FIL): $fil\n")
    check("voice script mentions rain chance", en.contains("60 percent") && fil.contains("60 porsyento"))

    // --- Premium ---
    check("annual ₱500 saves ₱88 vs 12 × ₱49", Entitlements.annualSavingsPhp() == 88)
    check("voice is premium only", !Entitlements.has(ph.weatherapp.core.premium.Feature.VOICE_READOUT, false) &&
        Entitlements.has(ph.weatherapp.core.premium.Feature.VOICE_READOUT, true))
    check("suspension alerts not live yet", !Entitlements.has(ph.weatherapp.core.premium.Feature.SUSPENSION_ALERTS, true))

    // --- 6-hour blocks (premium) ---
    val b = Windows.blocks6(t(3, 14))
    check("2 PM → afternoon block 12–6 PM first", b[0].start == t(3, 12) && b[0].end == t(3, 18) && b[0].kind == WindowKind.DAY)
    check("then evening, overnight, morning", b[1].start == t(3, 18) && b[2].start == t(4, 0) && b[3].start == t(4, 6))
    check("evening and overnight are NIGHT", b[1].kind == WindowKind.NIGHT && b[2].kind == WindowKind.NIGHT && b[3].kind == WindowKind.DAY)
    check("5:30 AM alarm skips to the morning block", Windows.blocks6ForAlarm(t(3, 5).plusMinutes(30))[0].start == t(3, 6))
    check("4 AM alarm keeps the overnight block", Windows.blocks6ForAlarm(t(3, 4))[0].start == t(3, 0))
    val today3 = java.time.LocalDate.of(2026, 11, 3)
    check("label: Morning · 6 AM–12 PM", Periods.label(b[3].copy(start = t(3, 6), end = t(3, 12)), Lang.EN, false, today3) == "Morning · 6 AM–12 PM")
    check("label: Tomorrow morning", Periods.label(b[3], Lang.EN, false, today3) == "Tomorrow morning · 6 AM–12 PM")
    check("label: partial afternoon", Periods.label(b[0], Lang.EN, true, today3) == "Afternoon · until 6 PM")
    check("label FIL: Gabi", Periods.label(b[1], Lang.FIL, false, today3) == "Gabi · 6 PM–12 AM")
    // In-progress block at 5 PM keeps its own name (regression: was "Overnight")
    val afternoonAt5 = b[0].copy(start = t(3, 17))
    check("5 PM partial block → Hapon · hanggang 6 PM", Periods.label(afternoonAt5, Lang.FIL, true, today3) == "Hapon · hanggang 6 PM")
    check("5 PM partial block spoken → this afternoon", Periods.spoken(afternoonAt5, Lang.EN).startsWith("this afternoon"))
    // A shortened 12-hour window (free) is still a 12-hour window, not a block
    val dayAt2 = Windows.current(t(3, 14)).copy(start = t(3, 14))
    check("free 2 PM window → Today · until 6 PM", Periods.label(dayAt2, Lang.EN, true, today3) == "Today · until 6 PM")
    val morningForecast = Consolidator().consolidate(ForecastWindow(WindowKind.DAY, t(3, 6), t(3, 12), sixHour = true),
        listOf(source("a", 50, 30.0, 8.0), source("b", 55, 30.0, 8.0)), null)!!
    check("6-hour block consolidates (6 points per source)", morningForecast.sourcesUsed.size == 2)
    val v6 = VoiceScript.build(morningForecast, null, Recommender.recommend(morningForecast), Lang.EN, t(3, 5))
    check("voice names the block", v6.contains("this morning, 6 AM to 12 noon") && v6.startsWith("Good morning"))
    check("voice greets by nickname", VoiceScript.build(morningForecast, null, emptyList(), Lang.FIL, t(3, 5), "Dan").startsWith("Magandang umaga, Dan."))

    println(if (failures == 0) "\nAll checks passed." else "\n$failures check(s) failed.")
    if (failures > 0) kotlin.system.exitProcess(1)
}
