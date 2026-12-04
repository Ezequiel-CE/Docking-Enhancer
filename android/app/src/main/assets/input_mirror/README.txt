input_mirror is the native daemon, built for arm64-v8a from android/app/src/main/native/.
It is tracked in git on purpose, so building the app needs no NDK.

Rebuild it with scripts/build-input-mirror.ps1 from the repository root whenever a native
source changes, and commit it in the same commit as that change. The script also writes
input_mirror.sha256, which scripts/check-input-mirror-sync.ps1 and the pre-commit hook
(scripts/install-hooks.ps1) use to catch a binary that drifted from its sources.
