---
name: android-validation
description: Diagnose the Windows Android environment, run parser/unit/lint/APK checks, or execute disposable emulator instrumentation tests for EntreTurnos. Use whenever validating Android or shared JVM changes.
---

1. Start at the repository or worktree root and inspect toolchain readiness with `.\scripts\verify-android.ps1 -Doctor` (checks JDK 17, Gradle wrapper, Python 3, Android SDK Platform 36, Build Tools 35.0.0, `adb` and Git state).
2. Run risk-appropriate checks via [verify-android.ps1](../../../scripts/verify-android.ps1):
   - Docs/discovery only: `.\scripts\verify-android.ps1 -FoundationOnly`
   - Parser changes: `.\scripts\verify-android.ps1 -ParserOnly`
   - Targeted Android unit suite: `.\scripts\verify-android.ps1 -TestFilter "*SyncTest"`
   - Full CI parity (discovery, parser, unit tests, release lint, unsigned release APK + synthetic asset allowlist): `.\scripts\verify-android.ps1`
3. For UI, theme, accessibility or calendar changes, boot a single disposable Android 16 AOSP emulator, confirm `ro.kernel.qemu` equals `1`, disconnect other devices and follow the emulator commands in [docs/validation.md](../../../docs/validation.md). Exercise dark/light themes, narrow width, large text, denied permissions and offline recovery using synthetic scenarios only.
4. Never commit screenshots, crash logs, personal APKs or real schedule data. Report exact commands, exit codes, variant/device, failures and any skipped tests (such as the personal-only online test on debug).
