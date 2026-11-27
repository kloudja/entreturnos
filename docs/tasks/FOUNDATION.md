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

## Baseline and clean-context handoff

A separate local clone of the tracked Android baseline was used on Windows with Python 3, JDK 17 and SDK 36. The personal bootstrap, URLs and signing inputs were absent. Two Python discovery tests, 22 parser groups and 161 app unit/Robolectric tests passed (no app failures, errors or skips). Gradle executed 87 tasks in 3m21s. Release lint reported zero errors and nine warnings, and Gradle reported a future Gradle 9 compatibility warning. The unsigned release APK passed the synthetic asset allowlist. The private workstation audit checked the generic APK and 123 local non-private-tree files for the known configured values/official workbooks, with zero matches. That check covers the known inputs only. Commands are in the [validation runbook](../validation.md). Android emulator, physical hardware, actual account flows, Loures, iOS simulator and both stores were outside these runs.

A fourth native agent received only the separate clone location and a short onboarding request with no inherited chat history. At `0016d84` it correctly identified the product purpose, owner decisions, actual Android modules, target architecture, IMP-01 input, KMP-01 evidence, build and validation paths, worktree ownership, unresolved requirements and release/spending boundaries. It verified the local links, settings and APK. The labels for the package-wide MVP and the two separate confirmations were recoverable from the repository. The follow-up edit makes the architectural decisions addressable by ADR ID and fixes the Windows JDK probe when Java is absent from PATH.

| Discovery check in the clean clone | Observed result |
| --- | --- |
| `python -B scripts/check-foundation.py`, working file SHA-256 and `git diff --check` | 15 tracked Markdown files and local link targets, two skills and Gemini's filename setting verified. Original roadmap bytes matched the intake hash. |
| Bundled `quick_validate.py` against each skill | Both passed frontmatter/name validation. A negative test in a disposable clone confirmed that the foundation checker rejects a link to a file present only on disk. |
| `codex --version` and `codex debug prompt-input` | CLI 0.171.0-alpha.13.2. The distinctive root instruction and each skill's description appeared exactly once in assembled context. No model request or prompt dump was needed for this check. |
| Gemini CLI | No executable in the checked environment. Actual Gemini context and skill discovery remain unverified. Use the [manual procedure](../collaboration.md) with an existing authorised installation. |

The onboarding reviewer reproduced the Windows PATH issue by inspection and distinguished the iOS UI launch/restart proof from a unit-only XCTest invocation. The revised runbook uses the configured JDK directly and specifies a real XCUITest or recorded manual simulator run.

The three original research drafts are retained in local research branches at `177258a` (A), `7c5a4ba` (B) and `1c4440d` (C). The integrated documents linked above include cross-review and owner corrections. The old workstation README and instructions remain archived locally in the ignored private directory. Historical phase documents remain local. No global configuration changed.

Next product work is [IMP-01](IMP-01.md). [KMP-01](KMP-01.md) can be prepared independently when authorised. Follow the [shared working agreement](../collaboration.md) to claim separate tasks. There is no queued push or release in this handoff.
