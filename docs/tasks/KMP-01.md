# KMP-01 — Prove one shared import on both platforms

**Status:** proposed, awaiting a separate implementation request and access to a suitable macOS runner or remote Mac. Source §§5–6, 21, 25. No app modules, CI jobs or store identities were created during discovery.

**Ownership.** One integration owner for Gradle settings, version alignment and shared contracts. Unclaimed. Baseline inspected `879ade19aa6ec0413799782e236c8c68de21b8d7`. On claim record an isolated `task/kmp-01-proof` branch/worktree and actual base. Use synthetic inputs. IMP-01 can proceed independently. Coordinate before sharing a fixture or changing an interface.

**Acceptance.** From the same SHA, retain actual Android build and run, macOS/iOS build and booted simulator execution. Display shared Compose navigation and Portuguese text, select a local synthetic schedule on both platforms, parse it through shared Kotlin logic, demonstrate Lisbon date/time behaviour and identical expected outputs, save a non-sensitive local selection and restore it after restart. Capture toolchain/runner/SDK, exact commands, elapsed effort, output and failure modes. Evaluate provider SDK interoperability here or in the immediately following account spike. Keep existing Android tests green. [PoC design](../architecture.md) · [Commands and gates](../validation.md)

**Handoff.** No iOS target, simulator result, migration or performance measurement exists at baseline. Confirm the Mac/Xcode/simulator combination and access terms, then reproduce the Android baseline and create the smallest isolated shared slice. Return the evidence and options before merging the experiment.
