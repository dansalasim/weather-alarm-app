# Weather Alarm App: Core Logic (v0.1)

Pure Kotlin with no Android dependencies, so it drops straight into the Android Studio project later as the `core` module.

## Files
| File | What it does |
|---|---|
| `model/Models.kt` | Data shapes: hourly points from each source, PAGASA advisory, day/night window, final window forecast |
| `engine/Windows.kt` | DAY 6 AM–6 PM, NIGHT 6 PM–6 AM (Asia/Manila). Decides which two windows the alarm card shows |
| `engine/Consolidator.kt` | Combines sources by median, rates agreement (High/Medium/Low), applies PAGASA rules, computes heat index |
| `engine/Recommender.kt` | Advice in English and Filipino (umbrella, water, heat, wind, flood, Signal) |
| `engine/VoiceScript.kt` | The sentence TextToSpeech reads at the alarm (premium) |
| `premium/Plans.kt` | ₱99/month, ₱949/year with 7-day trial; free vs premium features |
| `test/.../CoreChecks.kt` | 24 checks covering all of the above |

## Source priority (Nov 2026)
The same rule is used by the app and by the CDRRMO infographic tasks.

| What | Primary | Secondary | Last resort |
|---|---|---|---|
| **Heat index** | PAGASA iHeatMAP (City of Isabela: Brgy. Sunrise Village) | ECMWF + Meteoblue estimate | other models |
| **Day-to-day weather** (rain, temperature, wind) | ECMWF + Meteoblue (median) | PAGASA regional forecast | GFS, MET Norway, Open-Meteo |
| **Tropical depressions, storms, typhoons** | PAGASA, always | | |

- `SourcePriority` in `engine/Consolidator.kt` lists the primary models. Each value comes from the
  highest tier that has it; the sources actually used are in `WindowForecast.sourcesUsed` and shown as
  "Based on ECMWF + Meteoblue" on the forecast card.
- PAGASA as secondary: its wording becomes a rain chance (unlikely 20%, possible 40%, likely 70%,
  very likely 90%) and its min/max temperature is used.
- Tropical cyclone (a wind signal for the area, or a named cyclone in the feed's
  `warnings.tropicalCyclone`): PAGASA's wording and temperatures replace the models, in both directions.
- Official warnings still set minimum values: Signal No. 1–5 → rain ≥ 80% and wind ≥ 39 / 62 / 89 /
  118 / 185 km/h; heavy rainfall warning → rain ≥ 70 / 85 / 95%; thunderstorm advisory → rain ≥ 60%.
- Meteoblue needs an API key (`METEOBLUE_API_KEY` repository secret, or `-PmeteoblueApiKey=...`).
  Without one the app runs on ECMWF as the only primary.

### Heat index: one issuance everywhere
The app reads iHeatMAP's **latest issuance**, the same one the 5:50 AM Heat Index Advisory and the
nightly "Tomorrow's Weather" infographic use, and keeps every day in it (`hourlyByDate`), so after 6 PM
tomorrow's heat also comes from PAGASA, not from a model. The heat card shows the issuance
("DOST-PAGASA iHeatMAP · issuance Fri, Nov 27"), plus PAGASA's issue time when iHeatMAP publishes one.

## Thresholds to tune after the field test
- `Consolidator.Config`: agreement spreads (confidence only; no longer changes values) (20 / 40 points for rain, 2 / 4 °C for temperature)
- `Recommender`: rain at 40% and 70%, wind at 25 and 39 km/h, cool night at 22 °C

## PAGASA layer (v0.2)
Built from the two PAGASA products CDRRMO Isabela City already uses every morning:
- **Mindanao PRSD Regional Forecast (5:00 AM):** sky condition, temperature range, winds, coastal waters, synopsis.
- **iHeatMAP (barangay level):** hourly heat index from 8 AM to 5 PM.

`pagasa/PagasaFeed.kt` defines the feed and converts PAGASA's wording into a rain outlook:
- "...heavy rains" → very likely
- "rainshowers and/or thunderstorms" → likely
- "isolated" or "localized" → possible (no override; the other sources decide)
- no rain words → unlikely

`samples/pagasa-feed-2026-10-28.json` is a real example built from the Oct 28 infographics. `test/.../PagasaChecks.kt` runs 16 checks based on the Oct 22, 28 and 30 infographics.
