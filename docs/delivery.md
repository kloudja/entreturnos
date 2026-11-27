# Existing Android distribution

Android 0.5.10, version code 18, was tagged from `879ade1`. The generic APK channel serves existing Obtainium users. The public repo also has an unrelated web project on `master`. Future development stays in the public repo by owner decision on 2026-11-27. Coordinated store publication has its own acceptance and approval. [Release 0.5.10](https://github.com/kloudja/o-meu-mes/releases/tag/android-v0.5.10) · [Store gates](validation.md)

For completed, authorised implementations for the legacy channel:

1. Work against `android`, scope the final commit to the requested implementation, increment both `versionName` (patch by default) and `versionCode`, validate a fresh generic installation and an upgrade without data loss. Every version must operate standalone. Keep the personal APK at its authorised private destination.
2. Use a descriptive release-note subject and the final commit trailer `Android-Release: ready` only for that delivery. On the owner's Windows installation the Codex Stop hook checks branch, HEAD, upstream and trailer before running the atomic branch/tag push. If unavailable, the standing fallback is `.\scripts\release-android.ps1 -PushOnly`. It changes the remote.
3. Report submission when the push succeeds. The Windows scheduled task `EntreTurnos Android Release` checks CI, signs the generic APK locally, verifies package/version/certificate and publishes after CI passes. Its private log is `private/android-publication/publisher.log`. Check the asset before claiming publication. A clone alone has neither the scheduled task nor signing authority. [Release script](../scripts/release-android.ps1) · [Stop hook](../scripts/codex-stop-android.ps1) · [CI](../.github/workflows/android.yml)
4. Preserve the installed certificate, separate the personal build from every public artifact and verify synthetic-only release assets. The legacy script checks continuity with an existing local certificate. Final store identifiers, Play signing/upload keys and iOS certificates/profiles need an approved plan, including coexistence or update compatibility for current installations.

Planning branches, documentation, PoCs and iOS builds stay outside this flow. The owner has not authorised a release in the foundation task.
