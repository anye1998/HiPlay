# Build HiPlay

Use this procedure to build the HiPlay receiver app for an Android head unit.
Run the commands from the repository root, where `gradlew` and `settings.gradle.kts` are located.

## Modules

| Gradle module | Purpose | Output |
| --- | --- | --- |
| `:mobile` | The HiCar receiver app; produces the installable APK | `mobile/build/outputs/apk/debug/mobile-debug.apk` |
| `:common` | Compose UI, host activity and diagnostics shell | library |
| `:shared` | HiCar protocol, session, audio/video sinks, device and network work | library |
| `:hicar-auth` | Native HiChain / crypto support | library |

The CarPlay-era `:automotive`, `:home` and `:maphost` modules no longer exist.
Any document that still tells you to build them is out of date.

## Prepare the build environment

Install these tools:

- JDK 25.
- Android SDK Platform 37 (`platforms;android-37.0`).
- Android SDK Build-Tools 36.0.0.
- Android SDK Platform-Tools.
- Android NDK 28.2.13676358.
- CMake 3.22.1 (used by `:hicar-auth`; `:shared` builds its JNI with ndk-build, not CMake).

**The checkout path must not contain spaces.** `ndk-build` takes the project path from an
environment variable and cannot parse a path with spaces, so `:shared:configureNdkBuild*` fails with
`APP_BUILD_SCRIPT points to an unknown file`. `settings.gradle.kts` checks this at configuration time
and stops the build with an explanation rather than failing later inside NDK.

Use the Gradle wrapper included in this repository.
The first build needs an internet connection to download dependencies.

1. Open the repository root in Android Studio.
2. Install the Android SDK packages with **Tools → SDK Manager**.
3. Set **Gradle JDK** to JDK 25 in the Android Studio Gradle settings.
4. Wait for Gradle sync to finish.

For a terminal build, set `JAVA_HOME` to your JDK 25 directory and `ANDROID_HOME` to your Android SDK
directory. You can also specify the SDK directory in the root `local.properties` file:

```properties
sdk.dir=/absolute/path/to/Android/sdk
```

Keep `local.properties` outside Git.
Check the Java version before the build:

```sh
java -version
```

The output must identify Java 25.
On Windows, use `gradlew.bat` in place of `./gradlew` in the commands below.

## Build the main app

```sh
./gradlew :mobile:assembleDebug
```

Check that this file exists:

```text
mobile/build/outputs/apk/debug/mobile-debug.apk
```

The debug and release application ID is `com.anye1998.hiplay`; a debug build carries the
`-debug` version-name suffix instead of a separate ID, so the two cannot be installed side by side.

Debug builds are signed with your local `~/.android/debug.keystore`, or with the release keystore
when the release environment variables below are set. Installing over an existing copy requires the
same signing key; a different key is rejected by Android and needs an uninstall first, which drops
the pairing trust stored under `files/hicar-huks`.

### Use Android Studio

1. Open **Run → Edit Configurations**.
2. Select an **Android App** configuration, or create one.
3. Set **Module** to `mobile`.
4. Select this configuration in the toolbar.
5. Select the Android device.
6. Click **Run** to install the main debug app.

## Check the source build

Run the unit tests, the lint gate for every module, and the debug build:

```sh
./gradlew :shared:testDebugUnitTest :common:testDebugUnitTest \
  :shared:lintDebug :common:lintDebug :mobile:lintDebug :mobile:assembleDebug
```

Check that Gradle reports `BUILD SUCCESSFUL`. CI runs exactly this set; `:mobile` alone is not a
meaningful gate, because almost all of the code lives in `:shared` and `:common`.

Reports land in `shared|common|mobile/build/reports/lint-results-debug.html` (text form as
`lint-results-debug.txt`).

## Build a release APK

Release builds are **not** shrunk. Enabling R8 needs proof that the code reachable only by name
survives — the `app_process` entry points, the HiChain JNI, the `SystemProperties` reflection, and the
log text built from enum `name` values — and no instrumentation test covers an obfuscated build on a
car. `docs/RELEASE-NOTES-1.1.2.md` records the reasoning. Sign a release with these variables:

| Variable | Value |
| --- | --- |
| `ANDROID_KEYSTORE_PATH` | Path to your Android signing keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Signing key alias |
| `ANDROID_KEY_PASSWORD` | Signing key password |

Keep the keystore and passwords outside Git. Without `ANDROID_KEYSTORE_PATH` the build still runs
but produces `mobile-release-unsigned.apk`. No workflow publishes an APK: see below.

```sh
./gradlew :shared:testDebugUnitTest :common:testDebugUnitTest :mobile:lintRelease :mobile:assembleRelease
```

The output is `mobile/build/outputs/apk/release/mobile-release.apk`.
The public source archive matches the release tag and excludes signing keys, local configuration and
build output.

## Signing, and what a CI build can install over

Android refuses an update whose signing certificate differs from the installed one
(`INSTALL_FAILED_UPDATE_INCOMPATIBLE`), and the only way out is an uninstall — which deletes
`files/hicar-huks`, the HiChain pairing, so the six-digit code has to be done again. One certificate
therefore has to cover the car, this machine and CI: `fc212363…58c`, the one the head unit runs.

That certificate lives in the four repository secrets:

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | `base64 -w0 ~/.android/debug.keystore` |
| `ANDROID_KEYSTORE_PASSWORD` | `android` |
| `ANDROID_KEY_ALIAS` | `androiddebugkey` |
| `ANDROID_KEY_PASSWORD` | `android` |

It *is* the debug keystore AGP generated on the build machine; the well-known password is why it must
never reach the tree (`scripts/check_public_tree.py` rejects keystore files, and `mobile/build.gradle.kts`
fails the build if one appears in `assets/`). `mobile/build.gradle.kts` hands that signing config to
`debug` as well as `release`, so:

- an APK from `.github/workflows/android-release.yml` is signed with `fc212363…58c` and **installs over
  an existing install** — the workflow prints the digest it actually used, so this is checkable
  without a car;
- forks and pull requests from forks get no secrets, fall back to AGP's throwaway key, and those
  builds do need an uninstall first. `--print-certs` says which case a download is.

Anyone who can push a workflow to this repository can read those secrets, so push access here is
signing access. That is the trade for having installable CI builds; replacing the key later breaks
upgrades for every existing install, so it stays.

## Publishing a release

`.github/workflows/android-release.yml` builds and keeps the APKs as workflow artifacts; it has no
publish job and does not trigger on tags. A release is cut by hand from an APK built on a machine that
already has the key, so that the published file is exactly the one that was run in a car.

Since 1.1.3 the published artifact is the **`release` variant**, not `debug`: it carries no `-debug`
in its version name, is not `android:debuggable`, and is 7 MB smaller because the Compose UI tooling is
`debugImplementation`. Both variants take the same signing config, so either installs over an existing
install.

```sh
# 1. build, then align and sign with the key the car already trusts
./gradlew :mobile:assembleRelease
"$ANDROID_HOME"/build-tools/36.0.0/zipalign -f -p 4 \
  mobile/build/outputs/apk/release/mobile-release-unsigned.apk build/hiplay-<version>-unsigned.apk
"$ANDROID_HOME"/build-tools/36.0.0/apksigner sign \
  --ks ~/.android/debug.keystore --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out build/hiplay-<version>.apk build/hiplay-<version>-unsigned.apk

# 2. confirm the signer is the one the car already has (SHA-1 fc212363…58c) and that the build
#    carries no debug suffix and no debuggable flag
"$ANDROID_HOME"/build-tools/36.0.0/apksigner verify --print-certs build/hiplay-<version>.apk
"$ANDROID_HOME"/build-tools/36.0.0/aapt2 dump badging build/hiplay-<version>.apk | head -1

# 3. tag the commit the APK was built from, then attach the APK to a release
git tag -a v<version> -m "<one line>"
# `git push` may fail behind a client that only lets api.github.com through
# (`schannel: server closed abruptly`, `Empty reply from server`). Two ways out, both used for 1.1.3:
#   a) push through the local proxy:  git -c http.proxy=http://127.0.0.1:7890 push origin v<version>
#   b) when no proxy is available, create the tag object and the ref through the API:
#        gh api -X POST repos/<owner>/<repo>/git/tags --input tag.json   # {tag,message,object,type}
#        gh api -X POST repos/<owner>/<repo>/git/refs --input ref.json   # {ref,sha}
#      The API timestamps the tagger, so the object differs from a local `git tag -a`; drop the local
#      tag afterwards (`git tag -d v<version>`) and let a later `git fetch --tags` bring the remote
#      one back, otherwise every fetch reports "would clobber existing tag".
git push origin v<version>
gh release create v<version> --verify-tag --title "HiCar 接收端 <version>" \
  --notes-file docs/RELEASE-NOTES-<version>.md build/hiplay-<version>.apk
```

Verify the upload with the digest GitHub records, which is cheaper than downloading it again:

```sh
gh api repos/anye1998/HiPlay/releases/tags/v<version> --jq '.assets[0].digest'
sha256sum build/hiplay-<version>.apk
```

## Verify on a local Android 10 emulator

A head unit running Android 10 (API 29) is close enough to a tablet that most of the app can be
checked before installing in the car. The procedure below reproduces the bring-up that was used
to validate 1.1.2.

```sh
sdkmanager --install "emulator" "system-images;android-29;default;x86_64" "platforms;android-29"
avdmanager create avd -n hiplay-a10 -k "system-images;android-29;default;x86_64" -d pixel_2
emulator -avd hiplay-a10 -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect
```

What this covers:

- Cold start on API 29, the host screen and every settings tab, without a crash in `logcat -b crash`.
- The runtime permission prompt for `ACCESS_FINE_LOCATION`, which Android 10 needs for the
  local-only hotspot.
- The one-time VPN consent dialog raised by `HiCarWiredVpnService`; the wired path reports
  `VPN allowed; the cable can be driven now` afterwards.
- Start/stop cycles of the wireless receiver, which exercise the session teardown that used to be
  able to race.
- Diagnostic export through MediaStore: the report must appear as
  `/sdcard/Download/HiPlay/hicar-log-<timestamp>.txt`.

What it cannot cover, because the emulator has no Bluetooth adapter, no USB host controller and no
phone running HiCar:

- Discovery, pairing, HiChain authentication and the DMSDP handshake.
- Video and audio decoding, the two output lanes, and the key/touch input channel.
- NCM throughput over the cable.

Those still need one real car session. Everything up to the handshake can be driven anyway: the
emulator reaches `display: offering ...` and `wired: watching the USB port`, and the diagnostic log
names the missing piece (`HiCar needs Bluetooth switched on`).

## Correct build problems

| Symptom | Action |
| --- | --- |
| `APP_BUILD_SCRIPT points to an unknown file` | The checkout path contains a space. Move the clone to a path without spaces. |
| Gradle cannot find the Android SDK | Set `ANDROID_HOME` or the `sdk.dir` value in `local.properties`. |
| A required SDK or NDK package is absent | Install the listed package with SDK Manager. |
| Java or Gradle JDK version is incorrect | Set the terminal JDK and Android Studio Gradle JDK to Java 25. |
| Lint fails with `UnspecifiedRegisterReceiverFlag` | Register the receiver with `Context.RECEIVER_NOT_EXPORTED` from API 33 and suppress below that. |
| Android rejects an app update | Use the same application ID and signing key as the installed app. |
</content>
