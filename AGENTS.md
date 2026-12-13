# AGENTS.md

Instructions for coding agents that work on **HiPlay** — an Android head-unit app that plays the
"car" side of a Huawei HiCar session.

## What this repository is

| Module | Gradle path | Contents |
| --- | --- | --- |
| `mobile` | `:mobile` | The APK shell: `applicationId = com.anye1998.hiplay`, version, signing, launcher aliases, release check |
| `common` | `:common` | Receiver screen (`HiCarHostActivity`), settings screen (`HiCarSettingsScreen`), diagnostics, USB attach receiver |
| `shared` | `:shared` | Protocol and devices: RFCOMM/HiChain client, TCP control, DMSDP, HiSight/RTSP video, audio lanes, Wi-Fi P2P / local-only hotspot, the user-space NCM path, `src/main/jni` |
| `hicar-auth` | `:hicar-auth` | Native HiChain engine (`libhicarauth.so`), fetched from `scripts/fetch-hichain-sources.py`; degrades to "engine unavailable" when absent |

There is no demo app and no `samples/` module. If a document mentions `samples`, `home`, `maphost`,
`automotive` or `DiPlayActivity`, it is stale.

## Checks before reporting a change as done

```bash
./gradlew :shared:testDebugUnitTest :common:testDebugUnitTest \
          :shared:lintDebug :common:lintDebug :mobile:lintDebug \
          :mobile:assembleDebug
```

- All three modules must lint clean. `:mobile` alone is useless as a gate: it contains only the
  manifest, so it always reports "No issues found".
- The checkout path **must not contain a space**: `shared/src/main/jni` is built by ndk-build, which
  rejects spaces in `APP_BUILD_SCRIPT`. `settings.gradle.kts` fails fast with that sentence.
- `ANDROID_HOME` / `ANDROID_SDK_ROOT` (or `local.properties`) must point at an SDK with platform 37,
  build-tools 36 and NDK 28.2.

## Invariants that must not be "cleaned up"

1. **The signing identity is part of the product.** Android derives the app UID from the signature and
   the HiChain keystore (`app_hicar-huks`) is encrypted against that UID. Re-signing with a different
   key makes every existing pairing fail (`HC_VERIFY_PROOF_FAILED`). Never add a `signingConfig` that
   replaces the debug key, never set `signingConfig = null`, and never rename `applicationId`.
2. **No HTTP.** Every channel is a raw TCP/UDP socket. `network_security_config.xml` refuses cleartext
   except loopback; adding a host there is a product decision, not a convenience.
3. **No `usesCleartextTraffic`.** It never applied to raw sockets and only lowered the app's posture.
4. **`HiCarHostActivity` stays `exported="false".`** The launcher, USB attach alias, settings doorway and
   `HiCarUsbAttachReceiver` all live in this package (same UID, so `exported` is not consulted). The
   `…action.HICAR_HOST` integration door is a separate alias guarded by the signature permission
   `${applicationId}.HICAR_HOST`.
5. **A permission check precedes every privileged Bluetooth/Wi-Fi call**, and the call itself is inside
   `runCatching`. That is why several files carry `@file:Suppress("MissingPermission")`; do not remove
   the suppression without replacing the runtime check.
6. **Dynamic receivers need the export flag from Android 13 on** (`Context.RECEIVER_NOT_EXPORTED`,
   guarded by `SDK_INT >= TIRAMISU`). A receiver registered for an own action without it throws, and
   `runCatching` then hides a feature that silently never works.
7. **Nothing on the stop path may block the main thread.** `close()` on the audio lanes and the video
   sink interrupts and joins with a short bound (80 ms); a longer wait is an ANR on a slow head unit.
8. **minSdk is 24, but not everything exists there.** `SurfaceTexture(boolean)`, LocalOnlyHotspot and
   `Process.waitFor(timeout)` are API 26. Guard them with `Build.VERSION.SDK_INT`, degrade with a log
   line, and never let a `NoSuchMethodError` be the first symptom.
9. **Shared mutable state that crosses threads is `@Volatile`.** The controller's fields are read by the
   screen, the media threads and the stop path; a missing marker shows up as "sometimes the link does
   not come up", which is not reproducible later.

## Adding or moving a setting

The settings screen is one Compose file, `common/src/main/java/com/shilapi/xcertplay/HiCarSettingsScreen.kt`.
`SettingsSection` (there, around the `enum class`) is the list of cards; `HiCarSettingsScreen()` renders
them. A card belongs to exactly one group, and the group titles come from string resources.

1. Add the card as a new `SettingsSection` entry and render it in the same order the enum declares.
2. Every string goes into `common/src/main/res/values/strings.xml`. The default copy is Simplified
   Chinese on purpose; there are no `values-xx` folders for `common`, so do not invent one.
3. A setting that only takes effect at the next connection must say so in its description.
4. Prefer the existing helpers (row, switch row, button row) over new layout primitives; spacing and
   corner radius come from the constants at the top of the file.

## Where to look

- Protocol notes and measured sessions: `docs/HICAR_*.md`, `docs/OPENHC_COMPARISON.md`.
- Release history: `CHANGELOG.md`, `docs/RELEASE-NOTES-1.1.2.md`.
- Android-side debugging: `scripts/hicar-live.sh` (pulls the newest report from
  `/sdcard/Download/HiPlay`), `scripts/fetch-hichain-sources.py`.
- CI: `.github/workflows/android.yml` (tests, lint, debug build) and `android-release.yml` (main-branch
  and manual APK builds). **Neither publishes anything**: a runner-signed APK cannot be installed over
  the head unit's existing install. Releases are cut locally — `docs/BUILD.md`, "Publishing a release".
