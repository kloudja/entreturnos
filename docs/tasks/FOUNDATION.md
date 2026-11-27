# FOUNDATION — Discovery and engineering foundation

**Objective.** Make the public repository sufficient to continue product and engineering work from a fresh session. Integration branch `docs/engineering-foundation`, based on Android `879ade19aa6ec0413799782e236c8c68de21b8d7`, 2026-11-27. Scope covers shared instructions, analysis, planning, configuration and local validation. Product source, production infrastructure, signing and release are outside this task. The original owner roadmap was untracked on receipt. Its byte-preserved working copy has SHA-256 `bf4392038183615d934570fec3f7de9a2909b6e62a93b5fdbdf43463877f488f`.

## Independent investigations and cross-review

Three native Codex investigators read the brief independently, then exchanged their principal findings for criticism. Each drafted its own report in a separate worktree at the same base. The integration owner reconciled them with the owner's subsequent answers.

| Investigator and durable report | Criticism of the other workstreams and integration outcome |
| --- | --- |
| A · [Product and multiplatform architecture](../architecture.md) | Challenged B's discovery evidence: a CLI version alone cannot establish which instructions/skills it loaded. Challenged C's launch and budget assumptions: closed-track publication can change eligibility for managed publishing; uncertain charges after timeouts must remain reserved. Added both conditions. Split simulator execution from compilation, and fetched XLSX from accepted shifts. |
| B · [Context and agent engineering](../collaboration.md) | Challenged A's PoC and C's CI assumptions. A clean worktree lacked all the old agent docs and most helpers. Both platforms need comparable results on the same SHA with synthetic inputs. A proposed macOS workflow or a passing APK does not prove iOS execution or store readiness. Use tracked files and confirm runner/terms before a remote job. |
| C · [Quality, delivery and risk](../validation.md) | Challenged A's choice of storage as proof of portability and the assumption that a stable UID alone isolates users. Test restart and an import begun by account A that completes after a switch to B. Challenged B's configuration claims: check a clean tree, distinguish observed from documented discovery and account for the existing Stop hook. |

The review rejected copying the legacy publishing hook into Gemini, adding an unproven Google Sheets integration, introducing a database solely because KMP supports it, and creating provider-specific role fleets. The three independent reports and cross-reviews were available before a usage limit ended the investigators' sessions. Subsequent owner rulings P-01/02 appear in the [decision register](../roadmap.md).

## Baseline and handoff

A separate local clone of the tracked Android baseline was used on Windows with Python 3, JDK 17 and SDK 36. The personal bootstrap, URLs and signing inputs were absent. Two Python discovery tests passed. Gradle completed all 87 selected tasks in 3m21s with a Gradle 9 compatibility deprecation warning. Commands are in the [validation runbook](../validation.md). Android emulator, physical hardware, actual account flows, Loures, iOS simulator and both stores were outside these runs.

Next product work is [IMP-01](IMP-01.md). [KMP-01](KMP-01.md) can be prepared independently when authorised. Follow the [shared working agreement](../collaboration.md) to claim separate tasks. There is no queued push or release in this handoff.
