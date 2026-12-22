# IMP-01 — Verify Loures and Implement Multi-Institution Portuguese Schedule Import

**Status:** Phase 2 implemented, verified locally, and authorised by owner (2026-12-18) for integration on `main` and Obtainium delivery `android-v0.5.12` (`versionCode = 20`) for on-device testing.
- **Previously blocked school name resolved (2026-12-17):** The rotating school-nurse institution is officially **Colégio Pedro Arrupe** (replacing temporary neutral ID `colegio-pendente`).
- **Future extensibility note (out of scope for implementation now):** Schedules from a consultancy providing **SNS 24** shifts and the **CAC** unit (weekends/holidays, potentially distinct rates) will be supplied later; `SchedulePreset`, `PresetRegistry`, `OperatingCalendarPolicy`, and the N-workplace persistence model are designed for direct registration without core schema changes.

**Ownership and dependencies.**
- **Branch:** `task/imp-01-loures`
- **Base SHA:** `af0f19297e5b17b0be23b94916b29512ad058f2c` (`main`, after BRAND-01 and KMP-01 integration; modules `:parser`, `:app`, `:kmp-proof`, `:proof-android`).
- **Owner / writer:** Import investigator (Antigravity orchestrator + independent review via OpenAI Codex CLI `gpt-6.2-sol`). No push, merge or release without owner authorisation.
- **Dependencies & governance:** Source §§8–9, 12–15, decisions P-02 and P-05 in the [active roadmap](../roadmap.md); [architecture audit](../architecture.md); [universal importer contract](../ai-import.md).

## Phase 1 investigation & stakeholder answers (2026-11-28 – 2026-12-17)

All real samples remain strictly offline inside gitignored `private/imp-01-samples/` (zero real files, SharePoint URLs, colleague names, employee IDs or schedule rows committed or logged in Git).

### 1. ULS Loures — Precise (read-only SharePoint `.xlsb`)
- **Format:** Fresh anonymous HTTPS `GET` (`&download=1`, HTTP 200, 214,185 bytes) returned `application/vnd.ms-excel.sheet.binary.macroEnabled.12` — **BIFF12 (`.xlsb`)**, not OOXML XML (`.xlsx`).
- **Structure (17 monthly sheets, Aug 2025 – Dec 2026):** 7 visible + 10 hidden sheets; stacked vertical blocks for 3 UCSP sub-units (`UCSP Mealhada`, `UCSP Famões` -> `UCSP Caneças`, `UCSP Urmeira`) × 3 categories (`Enfermeiros`, `Auxiliares (AO)`, `Auxiliares Técnico (AT)`); no in-sheet legend; free-text coordinator clock notes in side columns (`AL`/`AM`) and 7 threaded comments; 0 weekend or national holiday shifts.
- **Stakeholder confirmations (2 nurses):**
  - Working times: Nurse A + workbook `H.Mensais` totals (`M=5h`, `T=3h`, `M/T=8h`) confirm `M = 08:00–13:00` (0 unpaid break), `T = 14:00–17:00` (0 unpaid break), `M/T` = both periods with `13:00–14:00` lunch gap. *(Discrepancy noted transparently: Nurse B cited `M = 09:00–13:00` and flagged a separate `CAC` unit operating weekends/holidays; preset defaults to `08:00–13:00` / `14:00–17:00` matching workbook arithmetic while per-source `confirmedTimesByCode` and per-workplace `OperatingCalendarPolicy` allow unit overrides without code changes.)*
  - Confirmed non-working codes: `FE`/`Fe` (Férias), `LM` (Licença de maternidade), `Dç` (Doença/Baixa), `LC` (Licença de casamento), `FA` (Falta). `*` remains unmapped so it triggers explicit review.
  - Multi-unit UX: Unified agenda displaying the UCSP sub-unit name; same-day `M` in one UCSP + `T` in another is valid; overlapping same-day codes across UCSPs warn via `SHIFT_OVERLAP`. Hourly service payment (`SERVICE_HOURLY`), Mon–Fri excluding national holidays.

### 2. Hospital IPO Lisboa — Internamento & Hospital de Dia (SISQUAL)
- **Format:** Primary real-world format confirmed as **SISQUAL Workforce Management PDF** (100% vector text streams, 0 raster images — deterministic extraction without OCR or AI). Printed photos remain covered by the future visual/hybrid pipeline ([ai-import.md](../ai-import.md)).
- **Stakeholder confirmations:**
  - **Internamento:** Continuous 24/7/365 (`CONTINUOUS_24_7`, including weekends, national holidays and overnight `N1` 22:30–08:30); continuous shifts without unpaid break deductions (`0 min` for `M`, `M1`, `M42`, `T1`, `N1`); same-unit double shifts (`M1T1` with 30-min handover overlap) merge into one continuous `08:00–23:00` (900 min) shift; training badges (`nº h`, e.g. `8h`) are informational modifiers that do not change shift hours; green text (`PF`) marks employee-requested swaps; salaried permanent contract (`SALARIED_CONTRACT`, payroll/overtime/night-weekend supplement calculation deferred until separately specified per P-06).
  - **Hospital de Dia / Consultas Externas:** Inherits IPO base dictionary + unit shifts (`M5`, `M6`, `M9`, `M10`, `T6` with 0 unpaid break; `MT1` 08:00–16:00 with 60 min break / 7h counted). Operates Mon–Fri plus selected Saturdays (`08:30–16:00`), so configured as `CONTINUOUS_24_7` to never drop Saturday shifts silently. Unconfirmed codes (`M27`, `MT3`, `LFAC`, `Lsv`, `JMéd`) remain intentionally unmapped so they surface as `UNKNOWN_OR_AMBIGUOUS_CODE`.

### 3. Colégio Pedro Arrupe (rotating school-nurse schedule)
- **Official name confirmed:** **Colégio Pedro Arrupe**.
- **Stakeholder confirmations:** Continuous weekday shifts `M = 09:00–17:00` (0 unpaid break), split afternoon `T* = 14:00–17:00` (0 unpaid break); `M*` start/end remains unconfirmed (`null` in preset — never guessed). Mon–Fri excluding national holidays + school holidays; WhatsApp image capture (future visual/hybrid pipeline); hourly payment (`SERVICE_HOURLY`).

## Phase 2 implementation summary (Option B approved)

1. **`:parser` module (pure JVM, zero external dependencies, backward-compatible):**
   - [Xlsb.kt](../../parser/src/main/kotlin/escala/Xlsb.kt) & [Xlsx.kt](../../parser/src/main/kotlin/escala/Xlsx.kt): Bounded pure-Kotlin BIFF12 (`.xlsb`) reader supporting `workbook.bin`, `styles.bin`, `sharedStrings.bin`, `sheet*.bin`, `BrtCellRString`, threaded comments, and fail-closed rejection on unknown `sheetData` records; `isSupportedSpreadsheetZip()` accepts both `.xlsx` and `.xlsb`.
   - [Presets.kt](../../parser/src/main/kotlin/escala/Presets.kt): Hierarchical `Entity × Institution × Unit × EmploymentType` model (`SchedulePreset`, `CodeDictionary`, `OperatingCalendarPolicy`, `PresetRegistry`) covering Precise Alhandra, Forte da Casa, ULS Loures, IPO Lisboa (Internamento & Hospital de Dia), and Colégio Pedro Arrupe, plus documented extension hook for future SNS 24 / CAC units.
   - [Parser.kt](../../parser/src/main/kotlin/escala/Parser.kt): Multi-character code support, `NON_WORKING` code classification, optional preset dictionaries (`TimeBasis.PRESET_DICTIONARY`), scoped `UNSTRUCTURED_TIME_NOTE` (quarantining only the affected person's row or commented cell rather than wiping out colleagues' shifts), sub-unit block provenance (`Evidence.subUnit`), workplace-scoped aliases, same-block homonym detection (`AMBIGUOUS_PERSON_MATCH`), and accent-mismatch hint (`POSSIBLE_ACCENT_OR_ALIAS_MATCH`).
   - [SisqualPdfParser.kt](../../parser/src/main/kotlin/escala/SisqualPdfParser.kt): Bounded vector PDF content-stream parser (uncompressed + `FlateDecode`), multi-month/multi-year 4-week rolling grids, leading/trailing context-day filtering, full period coverage check (`MISSING_DAYS`), Page 2 legend extraction, document-wide employee-ID/name homonym detection, compound cells (`M1Reab`, `M1T1` handover merge, `nº h` training modifiers, green `PF` swaps), and fail-closed `PDF_REQUIRES_VISUAL_IMPORT` on scanned PDFs.
2. **`:kmp-proof` module parity:**
   - [KmpXlsb.kt](../../kmp-proof/src/commonMain/kotlin/pt/entreturnos/kmpproof/KmpXlsb.kt), [KmpXlsx.kt](../../kmp-proof/src/commonMain/kotlin/pt/entreturnos/kmpproof/KmpXlsx.kt), [KmpScheduleParser.kt](../../kmp-proof/src/commonMain/kotlin/pt/entreturnos/kmpproof/KmpScheduleParser.kt): Pure-Kotlin `commonMain` BIFF12 reader + multi-character dictionary + scoped notes + sub-unit provenance + same-block homonym detection, preserving existing KMP-01 XLSX digest `2a3f01eb2e10` and adding bit-for-bit `.xlsb` JVM oracle parity in [JvmOracleParityTest.kt](../../kmp-proof/src/androidHostTest/kotlin/pt/entreturnos/kmpproof/JvmOracleParityTest.kt).
3. **`:app` module (Option B — generalized from `(1..2)` to `N` workplaces, `MAX_WORKPLACES = 20`):**
   - [WorkDomain.kt](../../app/src/main/kotlin/pt/escala/offline/WorkDomain.kt): `sourceSlot()`, per-workplace `OperatingCalendarPolicy` (`openDay(date, policy)`), N-slot `placeSlots()`/`sourceIds()`/`nameForSlot()`/`nameForSource()`, preserving legacy `shiftGroup` hashes and `ShiftEdit` resolution for slots 1 & 2 while supporting slots `3..20`.
   - [PersonalCodec.kt](../../app/src/main/kotlin/pt/escala/offline/PersonalCodec.kt): Lossless schema 1 -> schema 2 migration reading both legacy 2-slot and N-workplace JSON (`exactName`, `presetId`, `calendarPolicy`).
   - [LocalData.kt](../../app/src/main/kotlin/pt/escala/offline/LocalData.kt): Dynamic per-slot locks/guards, `.xlsx`/`.xlsb`/SISQUAL `%PDF-` validation and parsing in `LocalRepository`, single effective `presetId` precedence, `Preferences.addPlace`/`removePlace`/`nameForSlot`/`syncConfiguredSources` with `<= 200`-char name validation before persistence.
   - [ScheduleViewModel.kt](../../app/src/main/kotlin/pt/escala/offline/ScheduleViewModel.kt), [CalendarImport.kt](../../app/src/main/kotlin/pt/escala/offline/CalendarImport.kt), [EscalaUi.kt](../../app/src/main/kotlin/pt/escala/offline/EscalaUi.kt), [HomeUi.kt](../../app/src/main/kotlin/pt/escala/offline/HomeUi.kt), [FeatureUi.kt](../../app/src/main/kotlin/pt/escala/offline/FeatureUi.kt), [ShiftCalendarUi.kt](../../app/src/main/kotlin/pt/escala/offline/ShiftCalendarUi.kt), [MonthPresentation.kt](../../app/src/main/kotlin/pt/escala/offline/MonthPresentation.kt): N-workplace settings & dynamic source setup, "Adicionar local" / "Adicionar outra fonte", preset & 24/7 operating policy editors, sub-unit (`UCSP ...`) & modifier (`Reab`, `PF`, `Formação`) display, and 24/7 calendar rendering without breaking legacy weekday closures.

## Independent review & verification evidence

- **Independent code review (OpenAI Codex CLI `gpt-6.2-sol`, `-Mode review -Uncommitted`):** Caught 12 P1/P2 findings. Resolved all 11 in-scope findings in this branch (row/cell quarantine for own-row/comment clock notes; `<= 200`-char name validation before DataStore write; document-wide SISQUAL homonym detection; same-block spreadsheet homonym detection; fail-closed unknown `sheetData` records + `BrtCellRString` in XLSB; single effective `presetId` & clearable preset; preset-aware `combined` default; end-to-end `SisqualPdfParser` wiring in `LocalRepository`; SISQUAL trailing-day exclusion and `MISSING_DAYS` coverage verification; unified `MAX_WORKPLACES = 20` limit).
- **Local anonymized real-file smoke checks (offline, private samples never committed):**
  - Real ULS Loures `.xlsb`: 7 visible sheets -> 45 shifts (`180` & `300 min`), sub-units (`UCSP Mealhada`, `UCSP Caneças`, `UCSP Urmeira`, `UCSP Famões`) preserved, zero colleague-note sheet quarantines.
  - Real IPO Lisboa Internamento PDF: 2 vector pages -> overnight `N1` (`600 min`), weekend & holiday shifts, `M1Reab` (`Reab`), `M1T1` merged continuous (`900 min`), `M1 8h` (`Formação 8h`), green `PF` swaps, zero warnings.
- **Automated synthetic test suites:**
  - `.\scripts\verify-android.ps1`: `check-foundation.py`, Python discovery tests, `:parser:check` (26/26 JVM tests including [MultiInstitutionTests.kt](../../parser/src/test/kotlin/escala/MultiInstitutionTests.kt)), `:app:testDebugUnitTest` (including [MultiPlaceImportTest.kt](../../app/src/test/kotlin/pt/escala/offline/MultiPlaceImportTest.kt)), `:app:lintRelease`, `:app:assembleRelease`, `check-release-apk.py`.
  - `.\gradlew.bat --no-daemon :kmp-proof:testAndroidHostTest`: [KmpScheduleProofTest.kt](../../kmp-proof/src/commonTest/kotlin/pt/entreturnos/kmpproof/KmpScheduleProofTest.kt) (legacy digest `2a3f01eb2e10`), [KmpXlsbProofTest.kt](../../kmp-proof/src/commonTest/kotlin/pt/entreturnos/kmpproof/KmpXlsbProofTest.kt) (synthetic `.xlsb`) & [JvmOracleParityTest.kt](../../kmp-proof/src/androidHostTest/kotlin/pt/entreturnos/kmpproof/JvmOracleParityTest.kt).

## Remaining gaps (explicitly deferred to subsequent tasks)

1. **ADR-02 staged import confirmation UI:** Codex review noted that `LocalRepository.refresh()` still publishes newly parsed revisions directly to the personal view (preserving legacy Android `SyncTest` contract). Separating downloaded staging revisions from user-confirmed personal shifts belongs to the approved Stream 2 domain/import contract milestone.
2. **Local file picker for offline PDFs & photos / visual-AI hybrid route:** `LocalRepository` now handles HTTPS `.xlsx`/`.xlsb`/PDF sources; on-device document picker (`SAF` / iOS file picker) for local PDFs/WhatsApp photos (Colégio Pedro Arrupe, printed Hospital de Dia photos) and authorized visual/AI extraction follow [ai-import.md](../ai-import.md).
3. **Unconfirmed shift codes & future units:** `M*` (Colégio Pedro Arrupe), `*` (ULS Loures), `M27`/`MT3`/`LFAC`/`Lsv`/`JMéd` (IPO Hospital de Dia), ULS Loures `CAC` hours/rates, IPO salaried night/weekend/overtime pay rules, and **SNS 24** consultancy schedules remain explicitly unguessed pending future confirmation/samples.
4. **iOS simulator execution of new `KmpXlsb` code:** Windows verified `:kmp-proof:testAndroidHostTest` (JVM host + `commonMain`/`commonTest` compilation); macOS CI will exercise the iOS simulator binary once pushed after owner authorisation.

## Android 0.5.13 field fixes

The local changes are on `task/imp-01-fixes` at base `866da99`. Android uses version code 21 (`0.5.13`).

- **Owner decisions recorded (2026-12-18):** Keep schedule share links manual and private (never embed institutional URLs in public Git/APK artifacts); defer a local file picker (`SAF`) for now (test SISQUAL PDFs via a shareable OneDrive/SharePoint link); authorised for integration onto `main` and Obtainium release `android-v0.5.13`.
- Alhandra and Forte da Casa use confirmed M and T defaults, with strict in-sheet code validation and explicit per-code overrides. A workplace pause fills gaps in the configured break policy for spreadsheet and SISQUAL imports.
- The workplace editor brings together the source link, exact name, model, pause and existing workplace settings. The name picker reads cached spreadsheet values locally and requires the user to select or enter the name. A link change selects a separate cache scope. Clearing a link or removing an extra workplace preserves the other slots.
- Download feedback distinguishes removed sharing links, sign-in pages and other HTML responses. An uncached failure is visible across months. Pause warnings are grouped by workplace within the selected month.
- **Remaining 0.5.13 gaps:** WhatsApp/camera images (Colégio Pedro Arrupe, printed Hospital de Dia photos) remain unimportable pending the visual/hybrid pipeline; local offline file picking (`SAF`) is deferred; `1drv.ms` personal PDF links remain unverified on-device.

Verification used Windows, JDK 17 and synthetic data.

- `.\scripts\verify-android.ps1` exited 0. All 30 parser checks and 184 Android unit tests passed, including 26 `SyncTest` and 9 `FeatureUiTest` cases. Release lint, unsigned APK assembly and the synthetic asset allowlist check passed.
- `.\gradlew.bat --offline --no-daemon :kmp-proof:testAndroidHostTest` exited 0 with 9 tests passed.
- The pause options use selectable rows grouped for accessibility. The Robolectric editor test covers name suggestions, pause selection and saving. Device testing, including interaction with the name picker dialog, remains pending. ADB was blocked by the sandbox and the escalation request was rejected. [Compose radio button guidance](https://developer.android.com/develop/ui/compose/components/radio-button)

### P1 and P2 review follow-up

- Changing the workplace preset resets the combined-code setting. Keeping the preset preserves an explicit legacy setting. The synthetic Loures workbook exercises `M/T` with expected parts of 300 and 180 minutes, both with the original link and with a replacement link.
- Removed extra workplaces leave an empty entry in the source array. The repository excludes those entries from loaded schedules and includes them when calculating the next source ID. Workplace settings count towards slot occupancy, and the new-workplace editor starts from the target slot's preference. [Compose state guidance](https://developer.android.com/develop/ui/compose/state)
- Confirmed times that match the sheet legend retain the original evidence. The name picker retains accented variants and collapses case and whitespace duplicates. Workplace saves and removals restore the previous source configuration when the preference write fails with a non-cancellation exception.

Verification used synthetic data on Windows with JDK 17.

- `.\scripts\verify-android.ps1` exited 0 with 31 parser checks and 190 Android unit tests passed. Foundation and discovery checks, release lint, unsigned APK assembly and the synthetic asset allowlist check passed. The first complete run exposed an indentation lint finding in `Preferences.addPlace`. The explicit call syntax resolved it without changing behavior.
- `.\gradlew.bat --offline --no-daemon :kmp-proof:testAndroidHostTest` exited 0 with 9 tests passed.
- `adb devices -l` exited 1 because ADB could not create its configuration directory in the sandbox. The escalation request to list devices was rejected. Device validation remains pending.

## January 2027 copied-year hotfix (0.5.14)

- The owner authorised an isolated hotfix and Obtainium delivery. The release base was `ace7ac908aed144d0006016343f88a47bc4622fc` (`android-v0.5.13`), developed on `codex/hotfix-janeiro-2027`. The Schedule Hub checkout retained its work in progress.
- Both replacement SharePoint links returned Excel workbooks. A visible tab and its printed month label disagreed on the year. The full aligned Portuguese weekday grid corroborated the tab. The parser now accepts this evidence within a block and retains the conflict warning for a person whose block cannot be corroborated. The old sharing address returned HTML and could no longer supply a workbook.
- The new synthetic test reproduced the failure on 0.5.13. Final `:parser:check :app:testDebugUnitTest :app:lintRelease :app:assembleRelease :app:assembleReleaseAndroidTest` passed on Windows with JDK 17. The parser reported 33 checks and the Android suite reported 190 tests. The proof covers missing or inconsistent weekday data, ambiguous calendar patterns, a leap-year boundary, and complete, partial and offset secondary headers. Independent review confirmed the bounded per-block change after the findings on repeated headers were addressed.
- Private release instrumentation used `adb -s emulator-5572 shell am instrument -w` on a disposable Android 16 AVD. It reproduced the conflict in the published 0.5.13, then confirmed that the signed generic 0.5.14 upgrade read the cached January workbooks offline and retained historical shift IDs, a saved edit, source configuration and rates. A fresh generic installation downloaded both replacement workbooks and reproduced the results from cache offline. The APK asset check passed and package, version and signer were verified locally. The physical phone was outside the test environment.
- Delivery uses the existing Android workflow and the release signing procedure in [delivery.md](../delivery.md). The public APK contains the synthetic demo workbooks. Share links are configured locally in the workplace settings.
