# EntreTurnos

EntreTurnos helps Portuguese healthcare professionals turn a rota into a personal calendar and estimate gross earnings. Android 0.5.10 reads SharePoint XLSX files for Alhandra and Forte da Casa, works offline and exports selected shifts to a writable Google calendar on the device. Loures needs a representative import test. iOS, account-based profiles, portable backup and universal document import are development targets.

| When you need to… | Read |
| --- | --- |
| Start a task with any coding agent | [Shared instructions](AGENTS.md) |
| Establish what the owner requested | [Preserved source roadmap, §§1–27](future_roadmap.md) |
| Check an approval, dependency, open question or milestone | [Active roadmap, decision register and source map](docs/roadmap.md) |
| Take or resume a task | [Loures verification](docs/tasks/IMP-01.md) · [multiplatform proof](docs/tasks/KMP-01.md) · [branding and icons](docs/tasks/BRAND-01.md) · [handoff template](docs/tasks/TEMPLATE.md) |
| Trace current behaviour or prepare migration | [Architecture audit, contracts and compatibility matrix](docs/architecture.md) |
| Design or evaluate remote interpretation | [AI contract, evaluation, privacy and spending](docs/ai-import.md) |
| Set up Windows, run tests or prepare iOS/store validation | [Engineering and launch gates](docs/validation.md) · [Android verifier](scripts/verify-android.ps1) |
| Deliver an authorised legacy Android change | [Obtainium and signing](docs/delivery.md) |
| Coordinate independent agents or check discovery | [Collaboration guide](docs/collaboration.md) · [Foundation checker](scripts/check-foundation.py) |
| Check what this investigation actually verified | [Cross-review and evidence](docs/tasks/FOUNDATION.md) |

The current Android build uses JDK 17, Android SDK 36 and the Gradle wrapper. The [Android workflow](.github/workflows/android.yml) gives the CI command. There is no iOS build entry point at this baseline.

### Historical documents

Older Windows checkouts may contain `PLANS.md`, `prompts/00…07`, `parser/README.md` and `docs/{STATUS,DECISIONS,DISCOVERY,DATA_CONTRACT,QUALITY}.md`. These record Android phases and private-machine exercises. Earlier “source of truth”, version labels and phase-stop instructions there describe their dated checkpoint. Use the links above in a fresh checkout. The old decisions on read-only Excel, earnings, cache safety and calendar writes are carried forward in the shared records.
