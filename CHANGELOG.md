# 1.1.4 — the media path stops copying every frame several times

Details and the numbers: `docs/PERFORMANCE.md`.

- **One `Cipher` per record cipher, not one per record.** `HiCarRecordCipher` called
  `Cipher.getInstance("AES/CTR/NoPadding")` on every encrypt/decrypt and copied the input twice
  (`copyOfRange` past the IV + `copyOf` the IV). The video path calls it once per RTP record, several
  hundred times a second. It now re-initialises one shared instance (every method was already
  `synchronized`) and reads the record by offset (`IvParameterSpec(source, offset, 16)` +
  `doFinal(input, offset, length)`); new `decrypt(record, offset, length)` lets a caller decrypt out
  of its receive buffer. Measured on a desktop JVM: 7 954 → 1 528 bytes per 1 400-byte record.
- **The video path copies an access unit once, not five times.** `HiCarHiSightMedia` accumulates PES
  in its own growable buffer instead of `ByteArrayOutputStream.toByteArray()` per frame and
  decrypts from it by offset; `length` bounds each RTP record read into one reused buffer in
  `HiCarHiSightClient.receiveMedia`; and `HiCarVideoSink.offer` takes ownership of the decrypted
  array instead of `copyOf`-ing it into the queue. Every path that drops or consumes a frame still
  clears it, including a callback that throws. Before: ~100 KB of allocation per 20 000-byte frame;
  after: 20 151 bytes (the plaintext itself).
- **Audio UDP reuses its receive objects.** One `DatagramPacket` and a decrypt-by-offset call per
  datagram replace a fresh `DatagramPacket` and `Arrays.copyOf(buffer, length)` per packet.
- **`BydClusterSpeedReader` polls adb once a second, not four times.** The gain curve is evaluated
  at 1 Hz and freshness allows 4 s, so three of four polls were never read - and each poll is an adb
  shell stream, which makes adbd fork a shell process. The 6-second probe still gets ~6 samples.

- **The sound overview still drew `0 km/h，来源 无` out of a session.** 1.1.3 gave the speed card
  two idle sentences, but the summary line under the card on the sound pane was left unchanged and
  still printed a zero outside a session. It now uses the same two sentences as the card;
  `HiCarSettingsScreenTest.theSoundOverviewDrawsBothSilencesAndTheLiveLine` draws every running /
  in-session combination.
- **README and linked docs refreshed** against 1.1.3: the screenshot now shows the speed page
  (curve, source card, probe), "当前版本 1.1.1" and "还未上车" claims from the 1.0 era are replaced
  with the 1.1.0 car-verified reverse dial and the 1.1.1–1.1.4 test-only list, and the install,
  privacy and third-party notices describe HiPlay rather than the CarPlay-era app.

What was deliberately left alone (BLE advertising mode, socket timeouts, control-channel framing,
microphone packetizer) and why is in `docs/PERFORMANCE.md`, "刻意没有改的". Not yet run in a car.
465 unit tests (shared 420, common 45). Version 1.1.4 / 79 — built locally for car testing, not
published as a GitHub release yet.

# 1.1.3 — the speed card stops lying, and a probe that works parked

`.github/workflows/android-release.yml` used to publish a GitHub release on every `v*` tag, attaching
the APK the `release` keystore had just signed. That key is not `fc212363…58c`, so Android refused the
update in place (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`), and the uninstall that followed deleted
`files/hicar-huks` - the HiChain pairing, which then had to be redone with a fresh six-digit code. The
tag trigger and the `publish` job are gone; publishing stays manual so that the released file is the
one that ran in a car.

What changed is the key the four secrets hold. They now carry this project's own certificate, so a
runner build **does** install over an existing install and keeps the pairing. The workflow prints the
digest it signed with and says which of the two cases a download is; forks see no secrets and still
fall back to AGP's throwaway key. `docs/BUILD.md`, "Signing, and what a CI build can install over",
lists the secret names and why the key cannot be rotated.

- **The speed card printed `0 km/h，来源 无` whenever no session was running**, which reads as a dead
  speed source. It is not one: the monitor is created with the audio path and dies with it, so out of
  a session there is no reading at all. The card now names the silence instead of drawing a zero -
  `未在读取：还没连上手机` out of a session, `本次会话没有在读取车速` inside one (master switch off,
  or no audio path; the log line is `no speaker in this session`). `SpeedDetailPane` takes
  `inSession` for that, and `HiCarSettingsScreenTest` draws both states.
- **`试读一次`: both sources can now be checked without connecting a phone.** The live reading only
  exists inside a session, which is exactly when nobody is verifying that adb, the bus or the GPS
  answers. `HiCarSpeedProbe` polls the wheel-speed channel once, waits up to six seconds for a
  location fix, applies no gain and closes everything it opened; the page prints what each half
  said. A session is not required, and the probe is read-only.
- **"等待轮速" now says whether adb is the problem.** `BydClusterSpeedReader`'s poll carries the adb
  handshake (`BydAdbAccess.State`) into `HiCarSpeedStatus.vehicleBus`, so the line reads
  `等待轮速（adb 已授权）` / `未授权` / `127.0.0.1:5555 连不上` / `只支持 TLS 配对`. Before, that state
  was logged once at W and never shown, so a granted-but-unused channel and a missing one looked
  identical.
- **A saved probe snapshot without a wheel-speed entry no longer fails in silence.** That path
  returned null with no log, no error and no trace, and the only symptom was "等待轮速" forever. It
  now reports `不可用（the saved probe has no wheel-speed field）` and logs it once. A *missing*
  snapshot is no longer treated the same way: the default address is read instead, which is what
  `BydWheelSpeed.speedCommand` was already falling back to.
- **The published APK is the `release` variant now**, not `debug`: `versionName` carries no `-debug`,
  `android:debuggable=false`, and it is 7 MB smaller because Compose's UI tooling is
  `debugImplementation`. Both variants take the same signing config, so an upgrade still installs in
  place and keeps the HiChain pairing; local test builds keep the `-debug` suffix on purpose, so a
  screenshot or a log says which one it came from.

No protocol, audio or connection code changed.

# 1.1.2 — the teardown race, the API-24 holes, and a repository that describes itself correctly

No protocol change. This version is the result of an outside review, applied selectively: every
item below was checked against this tree before it was kept, and several of the review's own
statements contradict the code it shipped with (listed at the end).

- **`HiCarAudioSink`'s lane map was traversed without its lock.** `reset()` and `close()` iterated a
  plain `LinkedHashMap` while the audio receive thread could add a lane, so stopping the receiver - on
  the main thread - could throw `ConcurrentModificationException`. Reads, writes and the "is it
  closed" decision now happen under one lock, and both traversals take a snapshot.
- **`offer()` and `close()` raced over lane creation.** A frame that passed the `closed` check could
  create a lane after the shutdown sweep. The check and the `getOrPut` are one critical section now.
- **The stop path no longer holds the main thread.** Each lane joins for 80 ms instead of 300 (five
  lanes plus the video sink used to be up to 1.8 s), and both threads are interrupted first so an
  idle `poll` wakes at once.
- **No allocation per audio block.** Each lane keeps one scratch buffer, grown on demand, instead of
  a fresh `ByteArray` 25 times a second.
- **`SurfaceTexture(boolean)` is API 26.** On Android 7.x the video sink threw `NoSuchMethodError` on
  the first frame; it now declines the display service with a log line, so 7.x keeps everything but
  the picture. `README.md` says so in the requirements table.
- **Two more API 26 calls guarded**: `LocalOnlyHotspot` is only offered as a fallback backend from
  Android 8.0 on, and `Process.waitFor(timeout)` falls back to the unbounded call on 7.x.
- **A pairing code could be non-ASCII.** `String.format("%06d")` followed the device locale; a locale
  with its own digits produced a code the phone could not match. `Locale.ROOT` now.
- **`RECEIVER_NOT_EXPORTED`** on the USB permission receiver from Android 13 on: without it the
  registration throws, `runCatching` hides it, and the USB grant result never arrives.
- **`usesCleartextTraffic` is gone.** It never applied to raw sockets and only lowered the app's
  posture; `network_security_config.xml` refuses cleartext except loopback. Verified: this app makes
  no HTTP request at all.
- **`HiCarHostActivity` is no longer exported.** The `…action.HICAR_HOST` door became an alias with a
  signature-level permission. The launcher aliases, the USB attach alias, the settings doorway and the
  USB receiver are all in this package, so nothing the driver does changes. The USB alias stays open
  on purpose — the system cannot hold a signature permission — and the manifest comment says so.
- **Exports moved to `Download/HiPlay`**, and `canWritePublicDownloads` now says "Android 9 and older".
  The old condition claimed Android 11+ could write the folder with a plain `File`, which scoped
  storage refuses; the fallback only ever looked like it worked because MediaStore ran first.
- **Dead dependencies removed**: `media3-exoplayer`, `media3-exoplayer-hls`, `media3-ui`,
  `work-runtime`, `jmdns`, `bouncycastle` — zero references in the tree. The debug APK drops from
  26.3 MB to 18.7 MB.
- **CI**: lint now gates all three modules (it is green: warnings only, after the `MissingPermission`
  suppressions that document the runtime checks), and the checks workflow fetches the pinned HiChain
  sources — without them every check passed on an APK that could not authenticate.
- **Nothing is published from CI.** It was first gated on the signing secret; the `publish` job is now
  gone entirely, because a runner-signed APK cannot be installed over the head unit's existing install
  (see "Unreleased" above and `docs/BUILD.md`).
- **Repo hygiene**: the DiPlay-era `build-android-tv.yml`, the issue templates pointing at
  `shihabal3amri/DiPlay`, the CarPlay `DIPLAY_AUTH_ASSETS_DIR` path, the `Theme.Xcertplay` name, the
  unreferenced `settings-backup.html` / `settings-code.html` / `navigation_test.pcm`, and
  `rootProject.name = "xcertplay"` are all gone.

Corrections made on top of the review, because its own text contradicted its code: `README.md` and
`docs/BUILD.md` still said release builds run R8 (they do not — 1.1.2 keeps them unshrunk), `BUILD.md`
credited CMake to `:shared` (it is `:hicar-auth`; `:shared` uses ndk-build), `scripts/hicar-live.sh`
still pulled from `Download/DiPlay` after the folder was renamed, and `docs/LOCALIZATION.zh-TW.md`
documented a `values-zh-rTW/` tree and a deleted asset that do not exist. The release notes'
`SurfaceTexture`/`waitFor`/`LocalOnlyHotspot` claims were verified against the API levels in this
tree; the "45 lint errors" figure was not reproduced in full, but lint does go from red to green.

Not adopted: enabling R8 (no instrumentation test for an obfuscated build on a car), the
`hiplay-src` version bump to 77 without a matching `CHANGELOG` section (this section is it), and the
review's claim that closing `…action.HICAR_HOST` closes the third-party door — the USB attach alias
still opens the same screen, and the manifest now says so instead.

451 unit tests (shared 408, common 43), unchanged: the review added none, and the concurrency fix
above has no test that can fail without a device. Version 1.1.2 / 77.

# 1.1.1 — the wired link's own diagnosis

The cable session of 2026-12-10 22:02 ended by itself, recovered after a re-plug, and this tree
called it "the cable was unplugged". It was not: the phone closed the video socket, told the control
channel it was leaving, ended the audio session and reverted its USB configuration. A real pull
leaves the opposite trace — the detach comes first and the socket errors follow. Two events, two
signatures, and the log stated the one thing it could not see.

- **The wait was for a device that had already gone.** `awaitNcm` only asked "is there an NCM
  device that was not there before?". Four seconds into the wait the phone left the port, came back
  twice, and the car-info block that would have restored it sat in the queue behind a fifteen-second
  timer. `HiCarCableSwitch` now also answers "is the device the block went to still there?", so the
  wait ends when its subject does and the block goes to the device that replaced it. Three rounds at
  most, three seconds for a replacement to appear. The 20 s wait should become a few seconds;
  that number is an expectation, not a measurement - the next car session measures it.

- **A detach is not a cable.** It says what is known — the device this link was built on left the
  port — and the attach that follows says which of the two it was: a phone that comes back outside
  the NCM layout changed its own configuration.

- **`06/01/01 + 08/06/50` is PTP and mass storage**, not "vendor-specific". The old word sent the
  next reader looking for a protocol the phone never spoke. `HiCarPortLayout` names the layouts it
  knows and prints numbers for the ones it does not.

- **Network changes are visible now.** The first question after that log was "was the phone's
  hotspot just connected?", and nothing in this app watched `ConnectivityManager`, so the answer was
  unknowable. `HiCarNetworkWatch` logs default-network transitions (no behaviour change: the tunnel
  routes only 192.168.66.0/24).

- **Unreadable phone messages keep their bytes.** `module 3, type 0xFFFFFFFF, command 105` was
  logged as "ignored" and the four bytes that may have said why were dropped. Up to 16 bytes now go
  in as hex.

16 new cases (`HiCarCableSwitchTest` 7, `HiCarPortLayoutTest` 9). 451 total (shared 408, common 43).
Version 1.1.1 / 76.

# 1.1.0 — 2026-12-10

Both lines of work below are merged into `main` and released as 1.1.0. This section is a read of the
whole receive path after the reverse-dial work landed, looking for the same shape the last three bugs
had: a place where nothing happening was read as something being false.

- **Every round left a BLE scanner behind.** `startWireless` assigned `probe = HiCarAdvertisementProbe(…)`
  without closing the previous one, and only the teardown path closed it. A round that restarted — the
  normal thing after a phone goes away — added a second callback with its own "already reported" set,
  so one advertising phone was dialled once per round that had ever started, and the radio never went
  quiet. The field is now closed before it is replaced.

- **The two sides could both think they were dialling.** `dial()` checks `busy()`/`channelOpen()`
  after its connect, but the phone can dial in between that check and `adoptOutgoing`. The reverse
  socket is now refused when a control channel is already being served, which is the case where the
  driver is already looking at the phone's own channel.

- **A refusal, an unusable answer and no answer were the same thing in the log.** Command 4 has three
  outcomes, and only two were reported: accepted-with-a-channel, and refused. A phone that answered
  `status = 0` with a channel outside 1–30 was silently dropped (GGBondLab/OpenHC reports that as a
  refusal). It now gets its own sentence with the number in it, and — unlike a refusal — it does not
  latch: a second answer naming a usable channel is still dialled.

- **A phone that wants encrypted frames said so, and this side said nothing back.** The request
  (`tag 5`) is sent as 0 and the answer (`tag 6`) was only ever recorded as a bit. When the phone
  answers 1, this build cannot read the next frame, and the only trace was
  `HiCar protocol stopped: encrypted before authentication` one frame later. The switch is now kept
  as `peerFraming` and the log names it before the channel dies:
  `the phone answered with encrypted frames (tag 6 = 1); this build only reads plaintext`.

- **"Wrong band" was claimed for an access point that never said which band it used.** A null
  frequency was folded into the rejection path, so the log read *settled on unknown MHz, not an
  accepted 5 GHz channel* and the status said `hotspot band`. The cause was a pilot that did not
  report, which is a different repair from channel selection. Null is now reported as its own
  sentence and does not set `bandRefused`.

- **Two triggers could pass the cooldown at once.** The startup dial and an advertisement heard
  during it both read `lastAttemptMillis`, decided, and wrote it; a read-check-write with no lock let
  both through and opened two channels to one phone. Decide-and-record is now one step.

- **`createInsecureRfcommSocket(int)` can throw something that is not an IOException.** A vendor
  build's `SecurityException` or a closed adapter's `IllegalStateException` escaped the `catch`,
  leaking the socket and killing the thread that was about to serve it. Both dial paths now close
  what they opened and report the class. The success line also stopped saying "accepted on the
  phone" for a socket that merely connected.

- **The retry sleep could end the dial thread without a word.** `Thread.sleep` throws
  `InterruptedException`; nothing caught it, so an interrupted receiver silently stopped retrying.
  It is now caught, the flag restored, and one line says so.

- **"The oldest is the one dropped" was not true.** `HiCarPhoneRegistry` kept a `StringSet`, which has
  no order, so the phone evicted at the limit was arbitrary — possibly the one just used. The order is
  now stored as a list (newest last), with the old set still read so an update keeps its phones.

435 unit tests (shared 392, common 43). Built as 1.0.6 / 74 on the branch; the merge adds no code
and ships as 1.1.0 / 75.

**Verified on the car** (2026-12-10 04:02, `hicar-log-20261210-040631.txt`): the reverse dial
completed end to end with nobody touching the phone — `speaks first` → `asked the phone to open a
channel` → `opened auth channel 8` → `auth channel 8 connected by number` → HiChain → 5 GHz 5240 →
3.5 minutes of `4320` video AUs (6 dropped) and `10000` audio packets with none lost, two streams
`[1000, 1008]`. The same log disproved a claim this code had been repeating since 2026-12-09: a
phone also advertises `0xFDEE` while already connected, so the advertisement says "the service is
up", not "waiting for a car". Only comments and one log reason changed; `busy` already gated the
dial. See `docs/HICAR_MIGRATION.md` 7.60.

# 1.0.1 – 1.0.3 — the 2026-12-09 session's three findings

On `fix/cable-replug-and-wireless-redial` (1.0.3), merged into `main` as 1.1.0.

- **Music came out of the guidance speaker once, after a re-plug.** The 2026-12-09 log has the
  sequence in full: `nav focus: guidance is talking` → `audio: guidance is talking; the music lane
  moves to 声道 14 in 250 ms unless the phone splits the prompt out first` → `audio: media lane moved
  to 声道 14` → and only then the split notice. Two things had to go wrong together. The phone's
  split notice came more than the 250 ms grace after the prompt this time (it came within a few ms in
  the previous session), and the sink believed the phone mixed guidance into the music even though
  the stream had already proven otherwise: bus 8 was seen on the first packet of that session. The
  sink kept its own copy of "the phone splits", set only from a focus message, while the router —
  which sees the packets — knew. The sink now asks the router instead of keeping a copy
  (`splitEvidence`), `splitting` is volatile because the two readers are on different threads, and a
  packet on bus 0 counts as proof too: it is the same evidence and often the earlier one, since a
  prompt can arrive before any music does.

- **Wireless still needed a tap, and twice showed nothing at all.** All three rounds of the log carry
  `redial: no phone is connected on the hands-free, media or LE profile yet` — including the third,
  where the phone dialled in seconds later. A phone that is merely switched on and bonded is on no
  profile, so "ask the system what is connected" cannot answer the question it was asked. Two new
  triggers: at startup the phone this car last finished a session with is dialled blind (a refused
  connect costs a log line), and the self-scan now reports any 0xFDEE advertiser — a phone only
  advertises HiCar while its own app is looking for a car, which is exactly when a reverse dial is
  wanted. `HiCarReconnectTrigger` grew a `Trigger` enum so the log says which of them allowed the
  dial.

- **The cable re-plug fix works on the car** (this branch, unchanged): `USB: device detached` →
  `wired: the port is free; a phone plugged back in is driven again with a fresh car-info block` →
  `wired: car info may be sent — /dev/bus/usb/001/029 is a new insertion` → `car info 91 bytes -> 91`.
  A second session followed, with a new phone address (192.168.66.54).


On the branches `fix/audio-drop-and-first-prompt` (1.0.1) and
`fix/cable-replug-and-wireless-redial` (1.0.2), both merged into `main` as 1.1.0.

- **Re-plugging the cable did nothing until the app was killed.** The 2026-12-08 report: the cable
  works, it is pulled out, it is plugged back in, and the receiver sits there. Three separate
  dead-ends, none of which retried: `usedThisPlug` was a boolean that stayed true for the whole
  session and only cleared five seconds *after* an unplug (a normal-speed re-plug is 1-3 s, so the
  block was refused); nothing tried again after a refusal, because the device was already in
  `tried` and the attach broadcast does not repeat; and an opened port was only released on
  teardown while `pollPort` skips everything while a port exists, so one leftover port disabled
  every later insertion. The rule now lives in `HiCarCableInsertion` (unit-tested): a different
  `/dev/bus/usb` name is a new insertion and goes at once, the same name waits out the phone's
  settle time on the carrier thread instead of giving up, the port remembers which device it
  belongs to and is dropped when that device leaves the bus, and a detach clears the device from
  `tried`, any pending permission wait and the previous path. See `docs/HICAR_WIRED.md` §七.

- **The wireless start needed a second tap on the phone because this side never dialled.** In the
  2026-12-08 log the receiver logged `redial: watching for the phone's Bluetooth link` and then
  nothing: `ACTION_ACL_CONNECTED` never arrived, because the phone's link was already up before the
  app started — the ordinary case on a head unit. The reverse dial (OpenHC's 「自动连接手机」, the
  mechanism that starts a session with nobody touching the screen) was waiting for an event that had
  already happened. `HiCarAutoReconnect.dialKnownNow()` now asks the system which phones are
  connected (`BluetoothProfile.HEADSET`/`A2DP` proxies plus GATT) and dials the ones this car
  already knows, through the same rules and 20 s cooldown as the broadcast path; a failed dial is
  retried once, because a phone whose HiCar service is still waking up refuses the first one. A
  cable session also remembers the phone now: the phone announces its own Bluetooth address on the
  cable's control channel, and that is the address the wireless side has to dial. See
  `docs/HICAR_MIGRATION.md` §7.56.

- **A log line could silence the music for the rest of the drive.** The 2026-12-08 log ends the media
  lane with `audio: media playback stopped (IllegalFormatConversionException)` 180 s into a six-minute
  session, and every later heartbeat still said `audio=playing` because the datagrams kept arriving —
  the play thread had simply ended. The limiter line had been split into two literals with `.format`
  applied to the second one only, so `%d of %d samples` was given three doubles first. Every line the
  audio sink logs is now built by a typed function in `HiCarAudioText` (and formatted with
  `Locale.ROOT`), `HiCarAudioTextTest` formats each one, and a lane no longer dies from a bad block:
  `run()` catches per block, rebuilds the decoder and track, backs off, and logs
  `audio: <lane> recovered from <reason> (n so far)`. A play thread that has stopped is also started
  again on the next frame, which is the case the old code could never leave.
- **The first prompt of a session came out of the music channel.** The frame that says guidance is
  talking arrives *before* the notice that the phone splits the prompt into its own lane — 5 ms
  earlier in that same log. Until the split notice landed, a packet numbered on the split bus was
  routed as music, so the prompt's first syllable played through the music track. The router now takes
  the navigation-focus frame as evidence (`navigating`), so bus 0 is guidance from the first packet.
  On the music side, the lane no longer chases a prompt immediately either: it waits
  `HiCarAudioSettings.PROMPT_GRACE_MILLIS` (250 ms), which is long enough to catch that pair and short
  enough that a phone which really mixes guidance into the music has moved before the first syllable.
  The old behaviour built a track on the navigation channel and tore it down again inside 5 ms.
- **Audio focus is logged, and a duck is no longer a pause.** A head unit's own prompts ask for room
  rather than taking the session away; that now plays the music at 20 % instead of stopping and
  rebuilding it, and every focus transition prints a line (`audio: focus lost for now; the music lane
  pauses`). Without it, a session that went quiet because the car took the focus looked exactly like a
  broken stream.

# 1.0 — HiCar only, 2026-12-05

The first version that does the whole job on a car: wired HiCar runs end to end on a BYD 宋Plus
(Android 10), with the picture filling the screen, two audio lanes on separate channels, speech
uploading from the car's microphone, and a volume control the driver can use when the unit's own knob
is already at 1. What is and is not verified, with dates and the log lines behind each claim, is in
[RELEASE-NOTES-1.0.md](docs/RELEASE-NOTES-1.0.md).

- **Wireless is still not connected**, and the reason is now understood rather than mysterious: the
  advertisement goes out on a resolvable private address, so the phone has no BR/EDR address to dial;
  changing that needs a ROM-level change (`docs/HICAR_MIGRATION.md` §7.10). The cable is the
  supported path.

- **Music and guidance each get an output level, because the volume knob's lowest notch is too
  loud.** The car's own knob belongs to the car, is shared with everything else and stops at 1 —
  reported on 2026-12-05 as "even at level one it is too loud". The receiver can only turn its own
  volume: `HiCarAudioSettings` now carries `mediaLevel`/`navigationLevel` (0–100 %, default 100 % =
  exactly what the phone sent), applied as `20·log10(level/100)` dB in the same sample pass as the
  speed curve, so the curve still adds on top of whatever baseline the driver chose. A level is live
  (it is read when the samples are written, so dragging the slider is audible mid-session); the
  channel choice still waits for the next track, and the sink logs which of the two it did:
  `audio: levels music 35%, navigation 100% (music -9.1 dB, navigation +0.0 dB); applied from the
  next block on`. Zero is `-60 dB` rather than the `-inf` of `log10(0)`. The preview tone goes
  through the same level, or "试听" would answer the wrong question. Calls and prompts keep 0 dB:
  they have no slider, and a call's level is the phone's and the unit's hands-free path. A stored
  install that never saw this key reads 100 %, i.e. unchanged behaviour. Settings › 声音 › 输出音量;
  docs/HICAR_AUDIO.md has the mapping and the one case that still needs the car: whether the phone
  splits guidance (this one does) — if it ever mixes it in, the prompt rides the music stream and
  the navigation level cannot apply.

- **The size is resolved when the phone asks, not when the session starts.** Waiting one layout still
  leaves the case where the layout ran before the insets arrived. The screen now decides once at
  start (and says so in the log, so a run without a phone still records what it planned) and the
  controller re-measures at the first real use — the display service request or the video capability
  exchange, seconds after the phone connects — logging a correction if the number moved. Verified on
  the emulator at 1066×523: `content 1066×498 from box 1066×499` in status-bar mode and
  `content 1066×523 from box 1066×523` in full screen, both taken from the measured box rather than
  from arithmetic. The duplicated `setDisplayGeometry`/`setDisplaySize` entry points are gone; the
  lazy source is the only way in.
- **A start waits one layout before it decides the picture's size.** `getRootWindowInsets` answers
  null until the window has been laid out once, and a start woken by the cable can beat that — the
  same setting then offered the panel instead of the content area, which is exactly how one run was
  full and the next had bars. The start now runs after `doOnLayout` (400 ms ceiling), the offer is
  printed with where it came from (`box 1920×942`, `panel minus 138×0`, `displayMetrics …`), and a
  measured box that claims the whole panel while bars are shown is distrusted in favour of the
  estimate, because that box was laid out before the insets arrived.
- **The picture fills the screen again: the offer follows the window, not the panel.** On the car the
  2026-12-04 log shows `offering 1920×1080` and `decoder output 1920×1088` into a content area that is
  942 px tall (panel 1080 minus a 90 px status bar and a 48 px navigation bar). A 16:9 picture
  contained in that 2.04 box leaves about 129 px of black down each side. The same setting had been
  fine an hour earlier, when the same subtraction returned 942: `getRootWindowInsets` answers null
  until the window has been laid out once, and a start woken by the cable can run before that. So the
  start now waits one layout (400 ms ceiling) and the offer is measured from the laid-out content box,
  falling back to `displayMetrics` and then the panel. `HiCarDisplaySize.ofCanvas` decides what a
  canvas smaller than the panel means: same shape within 1% (1600×900 for 1920×1080, the 1.2
  compatibility scale) keeps 1080p so nothing is thrown away; a different shape keeps the canvas's
  own, 1920×942. The diagnostic line prints the measured box and whether it was measured.
- **Verified on the car on 2026-12-04 (0.2.42): wired HiCar runs end to end, and the microphone
  uplink carries speech.** BYD 宋Plus, Android 10: HiChain with the six-digit code, then 7200 H.264
  access units with zero dropped, AAC 48 kHz stereo downlink in two lanes (1008 + 1512), and nine
  microphone sessions of which two delivered a full ten seconds of speech at peak 22250 and 16254.
  The first session's socket was closed by the phone and the log said `capture ended (Socket closed);
  the picture continues` — the picture really did continue. On-car self-test:
  `峰值 30813/32767，92% 实时，… AAC 编码可用（16 kHz，8 帧）`, which also settles that this ROM has
  an AAC encoder. Evidence in `docs/HICAR_MIC_RESEARCH.md` §11.
- **The heartbeat line no longer says "waiting for the phone" while a session is up.** A four-minute
  stretch of that log read `HiCar waiting for the phone: 120s, connections=2 …` while 7200 frames
  were being rendered. The first word now follows `connections`: `waiting for the phone` when nothing
  is connected, `HiCar session up` when something is.
- **`RESETUP` says why it is unanswered.** The car log shows the phone sends it after closing the
  first uplink socket; OpenHC leaves it unhandled too, and the phone starts a fresh session two lines
  later. The message no longer reads like an unimplemented gap, and the comment records that inventing
  a reply is the bigger risk.
- **A format restated before `SETUP` is answered and applied.** Phones correct themselves between
  the trigger and `SETUP`; that `SET_PARAMETER` was being dropped by the "is this session open" gate,
  so the phone was then sent the format it had just replaced. It is now handled before the gate —
  answered always, applied when it belongs to the session being served.
- **诊断 shows what the session's microphone is doing**, in one line under the probe result: idle,
  capturing with which source, or why it stopped. The probe also says so when a session is already
  capturing, because then it measures contention rather than the hardware.
- **The microphone self-test also answers "can this unit encode AAC?"** — the one branch that cannot be
  tested at a desk otherwise. First run said "no frames", which turned out to be the encoder holding
  everything until it sees end-of-stream: `HiCarMicAacEncoder.finish()` now queues an empty EOS input
  and drains, and the same flush runs when a real capture ends, so the last frames of a spoken command
  are no longer left inside MediaCodec. With a real microphone attached the self-test reads
  `麦克风正常：峰值 71/32767，95% 实时，音源 VOICE_COMMUNICATION；AAC 编码可用（16 kHz，7 帧）`.
- **The microphone records the format the phone asks for, and says so when it cannot.** `2102` only
  suggests 16 kHz mono PCM; a phone that ignores it and asks for 48 kHz stereo AAC was being sent
  16 kHz mono PCM, which it cannot decode — indistinguishable from a dead microphone. `ParaAudio`
  (and a later `AudioParameter`) is now parsed by `HiCarMicFormat` and followed: sample rate,
  channels, and PCM versus AAC-LC (`HiCarMicAacEncoder` + `HiCarMicAdts`, PT 96). Note the two
  opposite `Codec` numberings, documented in the file. A format this unit cannot record is answered
  with `200` and the announced profile rather than silence.
- **A capture that is slow or silent is detected and repaired.** `HiCarMicCaptureWatch` (DiPlay's
  `MicrophoneCaptureCheck`) judges two seconds in: under 50 % of real time is `slow-capture`, an
  all-zero peak is `silent-capture`; either one moves to the next source —
  `VOICE_COMMUNICATION` → `VOICE_RECOGNITION` → `MIC` — and the verdict, peak and real-time share go
  into the log. Stereo requests are served by duplicating the mono capture.
- **诊断 › 麦克风自检** records two seconds with no phone attached and reports peak, real-time share
  and the source that worked: the check that can be done at a standstill instead of on a drive.
- `HiCarMicLoopbackTest` plays the phone against a real socket: trigger → `SETUP` → connect → read →
  decrypt → verify RTP and fragment headers, plus stereo upmix, `TEARDOWN`, and "the phone wants AAC
  and this unit has no encoder" — the whole uplink without a car.
- The session log now says which of the three microphone prerequisites is missing: switched off in
  settings, `RECORD_AUDIO` not granted, or announced and refused.

- **The voice assistant's microphone path is rebuilt the way OpenHC does it.** Asking the phone for
  the car's microphone used to end the whole session: the `mic1` handler required a four-step
  handshake (`OPTIONS → cryptoswitch → SETUP → PLAY`) that this unit's phones do not perform, and
  threw `HiCarWireException` on anything else — which the control channel treats as fatal, so the
  picture went down with the microphone. It also pushed encrypted UDP datagrams at the phone's
  `client_port` while the phone was dialling a `server_port` nothing was listening on. Now: the
  trigger is answered with `200` and then our `OPTIONS` (`TCP: 1`, `Simple: 1`, PCM), `SETUP` opens
  a real `ServerSocket` and the phone connects to it, and capture is 16 kHz mono PCM — no AAC
  encoder, no UDP. Unrecognised messages are logged and left unanswered instead of thrown.
  `HiCarMicPacketizer` writes RTP (PT 0, SSRC 0x44C, 90 kHz) with the twelve-byte fragment header in
  the same encrypted record the downlink uses. The service is announced with OpenHC's shape
  (`2005/2004/2003` empty, `2102` = PCM 16 kHz mono) instead of three numbers that meant nothing.
  **Not verified on the car yet** — the emulator has no microphone routing; the log lines to look for
  are in `docs/HICAR_AUDIO.md`.
- **The speed page shows guidance and call gain without the master switch.** `车速音量` used to draw
  the master switch and then, with it off (the default), a single summary sentence — the three
  sliders, the source and the two gain switches were behind `if (!enabled) return`, so "there is no
  guidance option here" was the only fair reading of the page. The page now has no master switch of
  its own (that stays one page up), a two-column layout from the design, and the lanes always on
  screen; with the curve off it says so in one amber line instead of hiding everything. The audio
  pane grew a `也跟着变响的通道` row, so the two lanes are discoverable without opening the page.
- **One `SettingSwitch`, so the cards line up again.** A second, identical-looking `SettingSwitch`
  without padding lived in `ConnectionSection.kt`; Kotlin's overload resolution picked it for every
  four-argument call, which is why text in a zero-padding card sat against the border and the switch
  had no gap. The duplicate is gone, the connection pane's four switches are one card with seams,
  and the card rows use one 16 dp / 12 dp rhythm with a `CardDivider`.
- **The switch is drawn at the size the design used.** `HiCarSwitch`: a 44 × 26 track with a 20 dp
  knob inside a 52 × 44 touch target, knobs moving through a lambda `Modifier.offset` so the row is
  not recomposed per frame. Material's `Switch` (52 × 32, 48 dp square) is no longer on either page.
- **Smaller inconsistencies, all from the same sweep.** Diagnostics' log-level chips are the app's
  own `ChipButton` instead of Material `FilterChip`; its log tail sits in a card and the probe
  buttons are outlined; `界面大小`'s selected chip says `标准` rather than a parenthesised sentence;
  the channel sliders no longer draw twenty-one tick marks; the text fields share the chips' 8 dp
  corner.
- **Two gaps the audit found.** The microphone switch existed only on the session bar, which is
  hidden by default — `声音 › 麦克风` now reaches it too. And `关于` had lost its version and licence
  lines; the version is read from the installed package, so a report names the APK actually on the
  unit.
- **The UI from the v3 prototype is in the app.** Both surfaces now follow the unit's own light/dark
  setting (`HiCarTheme`), with palettes drawn for a head unit rather than a phone: near-black rather
  than black so the hairline borders do not glow, a deep primary so a filled button is not glare at
  night, and no shadows anywhere — separation comes from a 1 dp border. The home page is two columns
  with the code as the one thing that is big, a QR placeholder that does not make the page jump, the
  three steps, and the log one link away instead of filling the lower half. The session page keeps a
  32 dp pill, two icon buttons and one 44 dp strip, all on a 62% scrim. The settings page becomes a
  200 dp rail of seven panes, with the speed curve's three sliders one tap deeper. Six icons are
  hand-drawn vectors; `material-icons-extended` is several megabytes for six 18 dp glyphs.
  Spacing is a 4/8/12/16/24 scale, and buttons are 12 dp corners rather than Material's pill.
- **The log can be switched off completely.** 设置 › 诊断 now chooses one of three levels instead of
  flipping a switch: 关闭 / 常规 / 详细. `关闭` writes nothing at all — not to logcat, not to the
  panel, not to the export file — so a tuned unit pays zero for logging; the crash record is the one
  thing still kept, because it is what explains a startup loop. `HiCarLogLevel` replaces the old
  boolean, the choice is stored as `hicar-log/level`, and an install that only knew the old
  `detailed` key keeps its setting instead of being reset. The line announcing `关闭` is written
  while the previous level is still in force, so the file ends with the reason it stops there.
- **The two overlay switches are independent again.** 0.2.35 tied them together — closing the bottom
  edge forced the overlay on, and the overlay switch greyed out — so that a session could never run
  with no controls. That guard was wrong for how the unit is used: both switches describe the unit
  and are set before the phone connects, and a driver who has finished tuning may want neither. Both
  can now be off; that is the one case worth a sentence, so the page shows one line saying the
  picture has no buttons and Back leaves the session (onDestroy closes the receiver). `HiCarOverlayPolicy`
  and its four tests are gone; a Robolectric test now pins that neither switch moves the other.
- **The bottom-edge call-out has its own switch.** `设置 › 显示 › 从画面最底部边缘唤出`
  (`HiCarOverlaySettings.edge`, on by default) decides whether the window's bottom 28 dp is borrowed
  from the phone to show a hidden overlay. Closing it returns that strip to the phone, which is what
  a driver who needs the phone's own gesture area there would want — but it also removes the only way
  back to a hidden overlay, so `HiCarOverlayPolicy` ties the two switches together: with the strip
  closed the overlay cannot be hidden, and the overlay switch greys out with a line saying why.
  Turning the strip off while the overlay was hidden pins it and records that in the preference, so a
  restart cannot rebuild a session with no controls.
- **The session overlay is a setting, defaulting to off.** `设置 › 显示 › 投屏时显示状态与控制条`
  writes `HiCarOverlaySettings` (preference, false unless asked). With it off the connected page draws
  the picture and nothing else — the picture fills the window on this unit, so every overlay pixel
  was covering something the phone was showing. The way back is the window's bottom 28 dp
  (`HiCarOverlayEdge`): a tap there shows the controls until the next tap, and that strip is no
  longer forwarded to the phone. A gesture that starts on the strip stays with the strip, so the
  phone never receives a finger that was not pressed on it; every other touch behaves exactly as
  before. The switch's description says all of this in the page, next to the switch itself.
- **The log has two levels, and the quiet one is the default.** `记录详细日志` lives in 设置 › 诊断 and
  starts off: per-message lines (touch rejections, every DMSDP/control frame, clock syncs, and any
  line repeated straight after itself) never reach logcat, the two in-memory lists, or the Compose
  snapshot. Handshakes, lane events, state changes and errors are kept at both levels — those are
  what a report is read for. `HiCarLogPolicy` holds the rule as pure Kotlin so it can be tested.
- **A session no longer repaints its whole page for a log line nobody can see.** `SessionUiState`
  used to carry the log list whether or not the panel was open, which put every appended line on the
  composition path of the session screen. It is now read only while the panel is showing.
- **The three pages moved out of the activity.** `HiCarHostActivity.kt` was 2,307 lines and every
  page was a private `@Composable` method on it, so a page could read `status`, write `settingsOpen`
  and call `startReceiver`. The screens now live in `ui/` and take a state snapshot plus a bundle of
  callbacks (`SetupUiState`, `SessionUiState`, `ConnectionUiState` + `ConnectionActions`, …); the
  activity keeps the host — state, controller, touch mapping, keys, log — at 1,972 lines.
  `statusText`/`failureText` moved with them, so the sentence the setup page prints and the one the
  exported report carries are produced by the same function. `VideoSurface` stays in the activity:
  the surface belongs to the decoder and to the touch mapping, and the page is given a slot that is
  only ever sized. Behaviour and layout are unchanged — this is a move.
- **`HiCarScreensTest` draws all three pages** in the branches that print different things: idle,
  on air with a real QR code (ZXing encodes and the bitmap is drawn), on air with a code that cannot
  be built, the session with the log open and closed, the diagnostics with and without a file to
  share. `statusText` is checked for every status. Composition was verified to actually happen, so
  these are not green no-ops.
- **UI copy moved into `strings.xml`, and the screens stopped carrying their own copy.** Both screens
  now read 199 strings from `common/res/values/strings.xml`, which is the default locale — a head unit
  booting in English still shows the Chinese labels rather than blanks. Three option enums dropped
  their `title`/`detail` fields (`HiCarWindowMode`, `HiCarVideoQuality`, `HiCarFrameRateMode`): the
  words a driver reads live in `ui/HiCarOptionText.kt`, and one of them had been printing Chinese into
  the English log line `display: window mode … (全屏显示)`. `HiCarSpeedStatus` no longer formats a
  sentence either — its tests now assert the numbers (`82.4`, `5.4`) instead of pinning copy.
  Spacing became `ui/UiSpace.kt` (nine named gaps) and `UiSize.qr`; thirty `.dp` literals with ten
  different values had no names before. The About text was wrong and is fixed: it claimed the wireless
  link was already connected on a car, when only the cable has been.
- **A Robolectric test draws the settings sheet**, with the speed curve on and off: every format
  string is executed, so a `%1$d` handed a `Double` fails here rather than in front of the driver.
- **Wireless: the unit's own 10 s network search is paused again during a Wi-Fi Direct group.** The
  class was written for CarPlay and lost its only caller when CarPlay was removed (`007c518`), so
  0.2.29 opened the same 5 GHz group with the scan still running — each scan takes a single-radio
  unit off the group's channel and the phone's video and audio packets sent meanwhile are lost.
  `HiCarController.holdNetworkSearch()` takes the lease once the offer is complete, both close paths
  release it, and a run that died holding it is recovered at the next start. Gated as before: Wi-Fi
  Direct only, Android 7.1+, approved network ADB, and a log line either way
  (`scans paused=true reason=done api=29`). Two unit tests pin the eligibility rules and that the
  lease is taken once and released once. **Not yet verified over the air** — the wireless path has
  not connected on this unit.
- **0.2.29 (48) verified on the car: guidance and music are separate again.** The 19:52 log shows
  `media lane started … 自动` and `navigation lane started … 声道 14`, then both lanes writing at once
  (`800 PCM block(s) on media` beside `800 PCM block(s) on navigation`) with `0 lost, 0 duplicate`
  over three streams (1000 guidance, 1008 music, 1512 prompts). The phone's split-focus message is
  parsed rather than ignored (`phone audio focus: type 14, split; wants focus; usage 12`). One
  cosmetic leftover: the first prompt of a session still moves the music to the navigation channel
  for a few dozen milliseconds before the split message arrives and moves it back
  (`docs/HICAR_AUDIO.md`, 19:52 section) — the fallback that does it is what a non-splitting phone
  needs, so it stays until there is a sample of one.
- **Build 0.2.29 (48) is the first build that carries the lane split.** 0.2.28 was cut seven minutes
  after the 19:14 log, so that log describes 0.2.27 (46) — the build without `HiCarAudioRouter`.
  Nothing was re-tested to reach that conclusion: the log's own header says `0.2.27-debug (46)`, and
  the fix commit is timestamped 19:23 against the log's 19:14. The version is bumped so a log can
  never again be read against the wrong code. Replaying the log's two packet shapes (ADTS behind the
  12-byte prefix, tails 8 and 4096) through `HiCarAudioMedia` into `HiCarAudioSink` now prints
  `media lane started … 自动` and `navigation lane started … 声道 14`, with no `lane moved` line when
  guidance starts talking (`HiCarAudioChannelSwitchTest`).
- **Audio: the phone really splits, and both lanes were being called music.** The 19:14 log carries two
  streams (tails 8 and 4096) and every one of them on the media lane. Three defects, all ported now:
  the payload tail is a *lane* number (`(1000 + tail) & 0xFFF`), so 4096 is lane 1000 = bus 0 =
  navigation, not "outside the range"; splitting is a session state entered by evidence, not a
  per-packet mapping, so bus 0 only means navigation once the phone has shown it splits (bus 8
  packets, a split focus message, or a policy with multiPolicy); and with a tail the prefix's length
  field does not apply, so ADTS has to be looked for between the prefix and the tail. Once splitting
  is known the music lane also stops moving to the navigation channel for a prompt — the prompt has
  a lane of its own. `HiCarAudioRouter` is the reference's state machine with 13 tests;
  `HiCarAudioBus.laneOf` does the lane arithmetic with the real numbers from the log.
- **Audio: guidance goes back to the unit's navigation channel while it talks.** Before the OpenHC
  port the sink had `setStreamType`, and the controller called it with the unit's navigation channel
  (14) on every guidance event — the 2026-11-20 session recorded that working. The port replaced it
  with `setNavigationFocus`, which only ducks the music, and the track stayed on the media channel:
  a prompt then played at the music's level, inside the music. `HiCarAudioSettings.streamForMedia`
  now decides it again — move the music lane to the navigation channel while a prompt talks, unless
  the phone really split guidance into its own stream, in which case the navigation lane already has
  it and the music stays put. The rebuild happens on the playback thread between buffers, the same
  place the old build did it, and both lines are logged.
- **Audio: the payload decides what it is, ported from the reference at 0.3.0.** Read against
  `GGBondLab/OpenHC` 0.3.0 rather than guessed from a log, the receiver had the premise wrong: the
  reference never assumes ADTS. `AudioDepacketizer` says so in its first paragraph — the encoding is
  taken from the payload (an ADTS header means AAC, otherwise PCM), not from what the car asked for —
  and this phone's `ParaAudio` says `Codec=0`, which is PCM. Three shapes now go through
  `HiCarAudioPayload`: ADTS; a 12-byte prefix followed by ADTS; and 16-bit PCM, with or without that
  prefix and with an optional four-byte bus tail. The tail wins over the SSRC, because a split stream
  changes the SSRC's low twelve bits per packet. PCM is played straight into an `AudioTrack` (byte
  order inferred from the samples, swapped only when it is really big-endian), AAC still goes through
  `MediaCodec`; the speed gain and limiter apply to both. The decision is logged once per change.
  Two handshake details were aligned at the same time: the 200 for the phone's trigger now goes out
  before the SETUP (the reference order), the SETUP headers are in the reference's order, and
  `ParaAudio` is parsed as name/value pairs so an unexpected field can no longer end the session.
- **Audio: the phone's stream is not ADTS, and every packet was being thrown away.** The 23:12 log
  shows the session finally coming up — SETUP, the phone's port, `AAC 48000 Hz, 2 channel(s)`, and a
  guidance-focus message — and then `audio: datagram rejected (audio ADTS header)` three times and
  silence. The datagrams arrive, decrypt and parse as RTP; only the last step failed, because the
  parser was written for the first phone, which wrapped every access unit in an ADTS header, and this
  one sends bare AAC. Payloads are now read as ADTS when they start with the sync word and as one
  access unit otherwise (stripping an RFC 3640 `AAC-hbr` AU header when its size agrees), with the
  sample rate and channel count taken from the phone's own `SET_PARAMETER`. The first three
  headerless payloads print their leading bytes, so the next report settles what the phone really
  sends instead of leaving it to inference.
- **Audio: the bus split is announced in the keys this phone reads.** Navigation and music were back to
  one stream. The speaker announcement carried the policy in numeric fields (`1000`/`1001`/`1002`
  inside `extendInfo`), which is how Huawei's guide spells it; this phone does not read them. The
  reference sends `MultiAudioBusCap`/`MultiAudioBusPolicy` as *strings* beside an otherwise fixed key
  set (`codecs`, `currentVolume`, `extendInfo`, `profiles`, `soundEffect`), so the announcement now
  matches that byte for byte, and `2003`/`2004`/`2005` are empty strings as the reference has them.
  `SETUP` also declared `Codec: 0` (PCM) while 2102 and the decoder say AAC; it is `1` now, and UDP no
  longer sends a `TCP: 0` header. The session heartbeat gained `audio=off|offered|playing`, because
  "nothing is heard" and "the phone never opened the speaker" were indistinguishable in a report.
  See docs/HICAR_AUDIO.md.
- **The HiCar desktop is no longer drawn for an 800×480 screen.** On the cable everything came back
  roughly three times the size of the car's own controls: the display service announced `800×480` at
  density `1.0`, and `his_video_formats` declared `160 × width / 800` (384 dpi at 1920), so the phone
  laid its desktop out for 800 dp and the car upscaled that into a 1920×942 picture. Both now come
  from one place, `HiCarScreenSpec.declaredDpi`: the panel's real pixels, the canvas the ROM really
  lays apps out on, and that canvas's density, with the picture's own upscale divided out. On this
  car that is 288 dpi — 1066 dp wide, the same as the car's own menus — and switching to a smaller
  canvas keeps the same apparent size instead of changing it. The device object also carries the
  geometry (1005/1006/1011/1012/1013), as the reference does. A new 界面大小 setting (更小/较小/
  标准/较大) scales it, and the `display:` line now prints panel dpi, logical size and the resulting
  dp so the next report needs no guesswork.
- **Wired: the handshake says `usb_connection=true`, and that is not an error.** The 22:21 log carried
  the cable through the whole nearby handshake — connectId answered, parameters answered, business 19
  answered with a port, the phone connected to it and its handshake envelope arrived — and then our
  own line killed it: `HiCar protocol stopped: usb connection`. That guard came from the wireless-only
  build, where a phone declaring `usb_connection=true` meant the two sides disagreed about the
  transport. On the cable the phone declares exactly that, by definition. The identity exchange now
  takes the transport as a session property: both sides must agree (`usb_connection=true` on the
  cable, `false` on Bluetooth, with the disagreeing value printed), the answer carries the same flag,
  and on the cable it also carries `pin_code` — the six digits on screen — when the phone's handshake
  asks for a code, because there is no QR code to scan. Bluetooth still sends no code.
- **Wired: the port in car-info is the nearby control channel, not DMSDP.** The 21:23 log carried the
  cable all the way — NTB parameters read, tunnel up, first block from the phone, ARP answered, and
  the phone dialling — and then refused it: `DMSDP: network connection from 192.168.66.28 before
  authentication; refused`. On the cable the phone's first TCP connection *is* the nearby channel
  (channel 6): it asks there for the authentication socket (business 19), runs HiChain over that, and
  then asks for DMSDP (business 20) — no Bluetooth at all (`ControlLink` in OpenHC). `HiCarCableControl`
  now serves that port: connectId first, the Bluetooth parameter answers, a fresh TCP listener whose
  port goes back for business 19, the entry port for business 20 once a key exists (held until then
  and written from the authentication thread), and a refusal for anything else. The authentication
  socket is served by the same state machine as the Bluetooth business channel, and the DMSDP
  endpoints no longer bind that port on the cable. Nine tests. **Unverified on the car**: whether the
  phone accepts encryption off on the cable (it does on Bluetooth; OpenHC echoes the phone's request
  and encrypts with key material this repository does not have) — an encrypted frame would be logged
  as such, not guessed at.
- **Wired: the whole cable path is now a port of OpenHC, not a patch per log.** Nine real differences were
  ported together: the VpnService is **bound** rather than started (Android 8+ refuses a background
  `startService`, and a head unit is in the background most of the time) and its TUN is limited to this
  app (`addAllowedApplication`), leaves IPv6 alone and routes only the phone's subnet; VPN consent is
  checked **before** car-info, so an insertion is never spent on a session that cannot build a tunnel;
  the tunnel is built while the NCM permission dialog is up; the NCM open order now matches (claim the
  control and data interfaces, read the NTB parameters, select the idle setting, send
  `SET_NTB_INPUT_SIZE` **while idle**, then the endpoint setting, then drain one connection
  notification); `bulkTransfer` distinguishes a timeout from a dead device by elapsed time; the port is
  scanned once a second for head units that do not deliver attach broadcasts; and the device filter is
  also declared on an **activity alias**, which is what gives the system's 「默认使用」 and removes the
  two permission prompts per insertion. While that alias is enabled the cable waits 800 ms for the
  system's own grant before it shows a prompt.
- **Wired: the phone switches, and the two things that stopped it afterwards.** The 19:21 log shows
  the cable path working as designed up to the switch — permission prompt answered, `car info 91 -> 91`
  accepted, the phone re-enumerated with a CDC-NCM control interface and two data ones — and then
  failing twice: the new device instance had no USB grant yet (reported as "another app may hold it"),
  and the VPN tunnel needed a consent the app had never asked for, with that reason going only to
  `android.util.Log` so the report showed just "no tunnel". Now the NCM device is asked for its own
  grant before it is opened, the VPN consent is raised from `onResume` ahead of the phone and the open
  port continues once it is granted, and the service's own lines reach the exported report.
  `startOnWorker()` also queues a step instead of dropping it when the carrier is busy — a grant that
  arrived one moment after a failed switch used to be swallowed.
- **Wired: the permission prompt, and one guess removed.** The 2026-11-28 log never sent the car-info
  block at all: the USB permission was requested twice and no answer ever arrived, so the phone stayed
  in its ordinary file-transfer layout (`06/01/01` PTP + `08/06/50` MTP) and nothing switched. Both
  requests were made from `onCreate`; the prompt is a system activity, so on this car a request with
  no visible window is dropped without a dialog and without a callback. The request now waits for
  `onResume` (`setHostVisible`) and is repeated at most three times, 4 s apart, logging each ask.
- **The product-id check is no longer a gate.** The previous build refused to send on any id it did
  not recognise and told the driver to turn USB debugging off — that was OpenHC's measured rule
  applied as if it were this phone's state, and neither the log nor the phone supported it (the port
  showed the ordinary layout and the build did not even record the id). Every Huawei/Honor device
  that is not already NCM now gets the block; the id and the transfer's return value are logged as
  facts. A block that is ignored costs one control transfer; a block that is never sent cannot be
  diagnosed.
- Also fixed, from the same comparison: the 32-byte device id is the handshake identity, not a hash
  of the raw fields (`HiCarCarInfo`, with tests — the old value described a car the phone had never
  authenticated with); an insertion is spent once and needs a 5 s unplug before reuse; the NCM poll
  skips devices that were already in that layout and no longer reads `serialNumber`, which throws for
  an unauthorised device; and the permission wait polls `hasPermission` every 250 ms for 60 s instead
  of waiting for one broadcast that can be missed.
- The setup page's QR code only appears once the wireless half is on air (`running && wirelessOn`).
  An idle receiver, or a cable-only run, is not advertising, and a code then sends the phone to a car
  that is not there — the failure reads as a bad code instead of a switched-off radio.


- `scripts/hicar-live.sh`: watch the receiver where it runs instead of exporting a log and carrying it
  back. `connect` re-dials itself after an adb server restart, and `log` / `shot` / `status` /
  `start` / `stop` / `settings` / `install` / `pull-log` cover a debugging round. `docs/HICAR_REMOTE.md`
  records the boundary in one place: the PC cannot host the receiver (BLE advertising, a 5 GHz access
  point and a USB host role are all outside what an emulator or a VM supplies), what the virtual
  Bluetooth in the official emulator actually is, and what a spare Android device can stand in for.


- **A refused permission no longer looks like an authentication fault.** The 2026-11-27 car log
  showed the whole HiChain succeeding and then `Wi-Fi Direct failed (IOException)` /
  `local-only hotspot failed (SecurityException: UID … does not have Coarse/Fine Location
  permission)`: the app had no Location grant (the applicationId change left it a new app with no
  grants), so no access point was ever opened and the phone had nowhere to dial. Three changes:
  `startReceiver()` now gates every path (button, cable wake, restored activity) — it asks for the
  grant and opens no radio until it has it; the 开始无线 path, which used to bypass the check, now
  asks too; and the setup page names the missing permissions and offers 打开应用权限, a deep link to
  this app's system permission page. A hotspot failure whose cause is a missing grant now says so
  in words instead of printing `失败：hotspot`.
- `requiredPermissions()` adds `ACCESS_FINE_LOCATION` below API 33. On 12/12L the Bluetooth runtime
  names do not cover the access point, and Wi-Fi Direct / LocalOnlyHotspot both gate on Location
  there — asking only for the Bluetooth trio left the hotspot unopenable with no dialog for the
  grant that was actually missing.
- **Wired: the switch was recognised wrongly.** `awaitNcm` filtered candidates by `serialNumber`,
  but a freshly enumerated device is not authorised yet, so reading its serial throws — and a strict
  compare then hid exactly the device the loop was waiting for. The Mate 80 Pro Max did re-enumerate
  (2 interfaces → 3) and the log still said "did not re-enumerate as NCM". `sameSerial` now treats an
  unreadable serial as a match, the wait grew from 8 s to 15 s, and the log prints every interface
  as class/subclass/protocol plus each Huawei device's layout (CDC-NCM / RNDIS / CDC but not NCM /
  vendor-specific) when the switch does not produce one. A denied USB permission now explains that
  each re-enumeration needs its own confirmation.
- The cable wake line is logged once per session instead of once per re-enumeration, so six identical
  lines no longer push the interesting ones out of a bounded log.


- **The car's own Bluetooth address can be read from the car.** Settings › 连接 gains
  从系统读取本机蓝牙地址. No ordinary app may ask the platform for it (`BluetoothAdapter.getAddress`
  answers the `02:00:00:00:00:00` placeholder since Android 6), so `HiCarBluetoothAddress` uses the
  adb shell this app already holds: `settings get secure bluetooth_address` first, then the
  Bluetooth service's own `address:` line out of `dumpsys bluetooth_manager`. The placeholder and
  malformed values are refused rather than filled in, because either would derive an identity no
  phone can match. The identity is deliberately not re-derived here: that is a pairing-level change,
  so the driver keeps the second press. The result line distinguishes "no source answered", "address
  is right but the identity is not derived from it", and "already consistent".
- `identity()` was split into `storedIdentity()` + a live derivation. Comparing the live value made
  an unsaved identity look applied (it is derived on the fly), which would have told the driver
  there was nothing left to do while the old string was still in the preferences.


- **`assembleDebug` produces an installable APK again.** The debug build type assigned
  `signingConfig = releaseSigning?.let { … }`, and an explicit `null` there *removes* the signing
  config instead of falling back to AGP's default, so the only output was
  `mobile-debug-unsigned.apk` — which a car refuses with "no certificate". The car keystore is now
  applied only when it exists; otherwise the build keeps `~/.android/debug.keystore`. Release stays
  unsigned without the four CI secrets, on purpose: signing it with a throwaway key would invalidate
  the HiChain pairing keystore on the next build. README says which file to install and why the
  signing identity must not change.


- The `HiCar 设置` desktop entry is now a real, invisible activity (`HiCarSettingsLaunchActivity`,
  `Theme.NoDisplay`, launches the host with `ACTION_SETTINGS` and finishes) instead of an
  `activity-alias`. An alias resolves and runs, but every launcher tested lists only one entry for
  two aliases that share a target; a real activity is an entry of its own. Its icon is redrawn bolder
  so the two HiCar icons can be told apart at launcher size.
  Known launcher behaviour, not fixable from the APK: updating the package in place can leave only
  one of the two icons on the desktop (`adb install -r` reproduces it on the emulator; a clean
  uninstall + install brings both back, and `query-activities` returns both the whole time).


- **Wired priority.** The cable is now the preferred transport whenever it carries packets: a
  carrier coming up closes the access point, the wireless DMSDP listeners, HiSight and the audio
  socket, and rebinds the same three ports on the tunnel's own address (`HiCarTransportArbiter`).
  The Bluetooth round is deliberately left alone — the phone authenticates over 0xFE35 whatever the
  network underneath is — and no Wi-Fi credentials are answered while the cable is in use. Pulling
  the cable stops the wired endpoints and starts a fresh wireless round; nothing restarts the round
  while the cable is carrying it. The setup page's button now owns only the wireless half
  (开始 / 停止无线 / 开始无线), so it cannot end a projection that is running over the cable.

- **A cable can start the app.** `HiCarUsbAttachReceiver` is declared in the manifest with a
  Huawei-only device filter, so inserting a cable cold-starts the process, opens the receiver and
  starts it with Wi-Fi off. A full-screen notification is posted first and cancelled by the
  activity, because Android 10 may refuse a background activity launch without telling anyone; the
  notification is the fallback the driver can still tap. `HiCarWiredSettings` gains `autoStart`
  (default on) and wired driving is now on by default, both switchable in Settings → 连接.


- One-press ADB authorization in Settings → 连接 → 车速总线（ADB 授权）. It runs the same handshake a
  PC does (`LocalAdb.connect(mayAsk = true)`), waits for the car's approval dialog when the adbd is
  secure, then proves the link with `shell id` and shows the user it came back as; on an adbd built
  with `ro.adb.secure=0` it returns READY without any dialog. The state is also checked read-only on
  start, so the page says 未授权/已授权/连不上 instead of leaving the speed source a mystery. After a
  successful authorization a running session rebuilds its speed monitor, so the car bus stops waiting
  for the 30 s retry.

- The picture geometry offered to the phone now follows the area the window really has: the panel
  minus the status and navigation bars the display mode leaves visible (`contentPixels()` →
  `HiCarDisplaySize.fitTo()`), instead of snapping to a 16:9 step. A 1920×1032 area is offered as
  1920×1032, so a phone that accepts the offer fills the window instead of being letterboxed into
  it. The handshake is still once per session, so a mode change re-lays out the current picture and
  the new shape lands on the next connection; Settings → 显示 has a "按当前区域重新取画面（会重连）"
  button for the driver who wants it immediately.
- The application ID is now `com.anye1998.hiplay` (was `com.shihab.diplay`), and the debug build no
  longer appends `.hudtest`: one ID for both builds, with a `-debug` version-name suffix. An existing
  install keeps its data under the old ID; the new ID starts with a fresh data directory, so the
  phone has to pair once more.

- Speed gain reaches guidance and calls: each of the three lanes has its own switch (music always
  follows), and the sink keeps a separate dB value per lane instead of one for media. Turning one off
  during a session zeroes that lane on the next PCM block, without touching the others.
- The settings page now shows **which speed source is answering** — car bus, location, held through a
  lost fix, or none — with the current speed and the gain in force, plus one line each for why the car
  bus or location is unavailable. The monitor publishes it once a second; a stopped session resets it
  instead of leaving a stale reading on screen.
- A second launcher icon, "HiCar 设置" (sliders), opens the same activity with the settings page
  already expanded. It is an `activity-alias`, not a second activity: a second activity would pause
  the receiver and black out the mirrored picture. The activity recognises the alias in its intent's
  component, and `singleTask` + `onNewIntent` make the icon work mid-session.
- README rewritten for the receiver, in Chinese only: what is verified on a car, what is only
  unit-tested, the requirement table, install and build steps, and the credits that the ports
  require. The English and Traditional Chinese READMEs are gone; `docs/LOCALIZATION.zh-TW.md` still
  covers the Traditional docs under `docs/`.

- Multi-touch: a touch packet now carries **every** finger down (up to ten), as a snapshot the phone
  diffs against the previous one. `ACTION_POINTER_DOWN`/`ACTION_POINTER_UP` go out as moves, only the
  first down starts a gesture and only the last up ends it, so a pinch on the phone's map works. The
  14-byte single-contact body with its timestamp is gone: it cannot express two fingers, and the
  reference implementation that runs on a real car sends the snapshot form.
- Picture quality: three sharpness steps (720p ceiling and a lower bitrate, the screen's largest step,
  or the same size with more bits) and a frame rate that follows the panel's refresh rate by default
  (quantised to 30/60/90/120) or is pinned to 30/60. Answered once per connection, and the settings
  page says so.
- Audio split by purpose: each route (music, navigation, prompt, call, ringtone) gets its own queue,
  decoder and track; a non-media lane making a sound drops the music to about a third locally instead
  of asking for a second audio focus — two requests from one app do not duck each other, they fight.
  Music and navigation channels can each be pinned to a legacy stream number (0 = automatic) and
  previewed with a short tone, which is the only way to find a vendor's navigation speaker.
- Pairing QR code on the setup page: `hicar://car/connect?…&mac=…&pin=…&ability=6`, rebuilt whenever
  the model, the head unit's Bluetooth address or the PIN changes; a placeholder address is refused
  with a sentence rather than drawn into a code that scans and connects to nothing.
- The access point opens **after** HiChain instead of before the advertisement, and a Wi-Fi
  negotiation frame that arrives first waits for it. A receiver with no phone in the car no longer
  takes the radio and drops the head unit's own Wi-Fi for nothing.
- Redial: when a known phone's Bluetooth link comes up, this side dials its `0xFE35` service — the
  reverse direction, which is the only answer to a phone that never dials on its own. Only phones
  that completed a session, at most one attempt per 20 s.
- Wired HiCar driven from user space: NCM interface claim, NTB16 framing, ARP replies, a `VpnService`
  TUN and two transport threads. Off by default — no part of it has run against a phone; see
  `docs/HICAR_WIRED.md`.
- Optional accessibility service that presses "允许" on the system's USB permission dialog, matching
  only a window that mentions USB **and** has a confirming button.
- The head unit's own Wi-Fi is asked back when the receiver stops (Android 10+ refuses, and the log
  says so and points at the Wi-Fi settings screen).

- Forward the car's steering-wheel and media keys to the phone, ported from OpenHC: media key
  events (play/pause, stop, next, previous, rewind, fast-forward, play, pause) become UIBC key
  packets, with the pairing rules that keep a held key from sticking — auto-repeat swallowed, a
  missing up patched, an orphan up handed back to the car, and the same event arriving from both
  the window and the media session forwarded once. A media-button session covers the case where the
  driver switches away from the receiver, and only exists while the speaker holds media focus.
- Parse the phone's `his_uibc_capability` answer and log which input events it selected: "the
  steering wheel does nothing" and "the phone never asked for keys" are now distinguishable.
- New setting: 方向盘按键转给手机 (on by default), applied immediately, mid-session included.
- Documented the rest of OpenHC's ideas in `docs/OPENHC_COMPARISON.md` §6 with a priority order;
  `docs/HICAR_KEYS.md` records what is verified (unit tests, emulator key injection) and what still
  needs a car (whether the phone selects keys, whether the background session gets them).
- Remove CarPlay from the inside out: the AirPlay, MFi, iAP2, orchestration, media, location, HUD,
  cluster and Car App Service code, the CarPlay activities and settings screens, their layouts,
  icons and translations, the two sample modules, and their tests. What is left is the HiCar
  receiver, the hotspot it needs, the BYD vehicle data the speed feature reads, and one launcher
  entry.
- One activity, three surfaces: a setup page (connection code, Start, log tail), a session page
  (the picture, Stop, Back/Home, microphone, log, settings) and a settings page drawn **over**
  whichever is behind it, so opening settings during a connection does not pause the surface the
  decoder writes into.
- Display setting with three modes — fullscreen, status bar, status bar plus navigation bar —
  applied to the live window. The content pads by exactly the bars it keeps, and the picture is
  fitted to its own aspect ratio instead of being stretched, so neither the shape nor the touch
  mapping is wrong when a bar appears.
- Speed-linked music gain is editable while connected: start speed, full speed, ceiling and source
  (car bus first, then location, with the tunnel hold and fade), pushed into the running audio path
  by `HiCarController.refreshSpeedVolume()`.
- Dark theme, new vector icon, `HiCar` label; the hotspot no longer depends on CarPlay types
  (`HotspotSecurity`, `HotspotFailureException` live in `network` now).

# DiPlay 0.2.22 — 2026-10-28

- Fix the two 0.2.21 regressions: connect wireless CarPlay over the car hotspot again on BYD DiLink 3.0/4.0 and other units where 0.2.21 took a mobile-data interface for the hotspot, and keep wireless music at the iPhone's speed from the first second instead of 1.5 % fast with stutter (#936, #950, #993, #1070, #1080).
- Record the driver's voice in WeChat voice messages, Voice Memos and dictation over USB by sending 48 kHz microphone audio in packets that fit the link, and hear music and navigation again after calls on head units that were already in their call state (#1148, #994).
- Connect wired CarPlay on the first attempt after a replug or reconnect, start wireless up to 20 s sooner on slow resolvers, reconnect after Wi-Fi drops on Android 8–9, retry as soon as Bluetooth turns on, and bring CarPlay to the front when auto-start finds it already connecting (#962, #1057, #972, #1042, #914, #1085).
- Name known connection problems on the CarPlay screen and Home, including an unpaired or unchosen iPhone, car hotspot problems, a car that sees no USB device, a VPN that cannot be allowed and an iPhone that sends no picture (#1058, #1060, #1062, #1066, #1096, #1097, #1045).
- Fix two-finger gestures, stop the quick-menu swipe tapping CarPlay, coalesce drags behind a slow connection, show the saved CarPlay size and frame rate, and add the dashboard map on the Denza N9 and Lynk & Co 03, a full-screen DiLink 3.0 dashboard map and steadier cluster album art (#912, #922, #1134, #1032, #934, #1049, #843, #956, #1033).
- Add Korean and Turkish, and options that are off by default: keep CarPlay in the launcher card, navigation prompts that ask for audio focus, calls at the call's own rate and an interface for Existing Wi-Fi; send ECARX wheel speed and gear; accept lane guidance; and harden DiPlay against oversized or forged input from other devices and apps (#1105, #999, #1052, #1051, #898, #1113, #1089, #1028, #1122, #1123, #1125–#1129, #1131–#1144).

See [0.2.22 release notes](docs/RELEASE-NOTES-0.2.22.md) for contribution links and limits, and [validation](docs/VALIDATION.md) for checks. Full-release vehicle acceptance is not claimed.

# DiPlay 0.2.21 — 2026-10-17

- Fix the 0.2.20 music lag by counting the music still waiting to be decoded in the clock adjustment, and bring music back after an interruption when the iPhone plays again (#814, #804).
- Let wired CarPlay recover by itself: retry when the iPhone never opens its session, stop waiting forever for an ignored mode request, keep an attempt that recovered before its retry, and lower navigation guidance in the audio itself (#907, #841, #876).
- Stop DiPlay closing when the software Opus encoder fails a check, name the wireless startup failure and refused permissions on the CarPlay screen, stop re-asking about the car hotspot on Android 13, find car hotspots on VLAN interfaces, wait for Bluetooth that is turning on, and save the CarPlay menu settings when an unused hotspot is empty (#866, #824, #795, #893, #885, #822, #853).
- On BYD head units, hand the dashboard back to the car when CarPlay ends, survive the DiYou desktop card, warn again about a car hotspot that stays off, open BYD's own screens on DiLink 1.0, hide the call popup on Android 10+, clarify the call key setting and offer DiLink 7.0's split screen (#909, #827, #794, #845, #842, #875).
- Install on Android 7.0, add Italian, and add options that are off by default: temporary system bars, black rounded corners, a play/pause wheel key, double press for Siri, car hotspot import, a home-screen bubble, the car's own music rhythm and music data for it (#847, #863, #818, #811, #823, #813, #769, #844, #695, #908).
- Record more in the diagnostic report: DiPlay's own frames in the crash record, the USB devices Android lists while waiting for the iPhone, a wheel-speed line each minute, and the USB network traffic when the iPhone never opens CarPlay; note screenshots under screen turning (#827, #830, #862, #907, #864).

See [0.2.21 release notes](docs/RELEASE-NOTES-0.2.21.md) for contribution links and limits, and [validation](docs/VALIDATION.md) for checks. Full-release vehicle acceptance is not claimed.

# DiPlay 0.2.20 — 2026-10-15

- Keep music playing when a head unit's audio clock drifts by adjusting its playback rate, run DiPlay's audio threads at audio priority, and keep separate music buffers for wireless and USB (#788, #740, #746).
- Play calls that a head unit sends to its earpiece on the loudspeaker, add Calls on the loudspeaker for phone and tablet head units, open the microphone for app voice messages, open Siri once per press of BYD's voice key, and record calls in the car's phone audio state from the voice-recognition source (#797, #704, #698, #774, #786, #770).
- Start wired CarPlay when a USB audio driver holds the iPhone, within seconds after Save and reconnect, after a VERSION reply that follows a reply trailer, and on Android 17 (#699, #714, #744, #708).
- Turn the car hotspot on through the system shell, or without ADB on head units that aren't BYD on Android 8.0–10; let Connect in the "Car hotspot is off" dialog connect; add a switch for the Wi-Fi Direct scan pause; and skip 5 GHz Wi-Fi Direct channels on head units without that band (#699, #748, #775, #777, #789, #768, #740).
- Find the dashboard cluster on controller 13 and 17 firmware and the Leopard 5 Ultra, hide the DiLink 4 cluster routes on DiLink 3, fall back from HEVC to H.264 without a hardware decoder, show CarPlay with FFmpeg-backed decoders, and group the settings menu inside CarPlay by goal (#714, #734, #707, #710).
- Record DiPlay's last crash, the wheel and media keys it received, the car Bluetooth pause, app-call vocoder info, music rebuffers and the USB devices listed while waiting for a CH341 adapter in the diagnostic report (#700, #702, #788, #740, #759, #793).

See [0.2.20 release notes](docs/RELEASE-NOTES-0.2.20.md) for contribution links and limits, and [validation](docs/VALIDATION.md) for checks. Full-release vehicle acceptance is not claimed.

# DiPlay 0.2.19 — 2026-10-12

- Start wired CarPlay several seconds sooner by not waiting 2 s on each refused USB network write, ask for CarPlay mode first on iOS 26, grant USB access through approved ADB on Android 7.1–9 head units without a USB permission page, and let Auto-confirm USB permission find the system dialog (#644, #689).
- Report the playback position of 16 kHz calls, Siri and navigation prompts at their own rate instead of three times too fast, restart a microphone whose first read fails, and stop background music underruns from a 0.5 s audio wait (#644).
- Keep CarPlay from restarting at the first touch with the DiLink 4 dashboard map on and from staying scaled down after the reversing camera, show the last picture when a SurfaceView output comes back, and redesign the in-CarPlay settings menu (#663, #674, #669, #642).
- Japanese, complete Traditional Chinese with guides, and 67 more Arabic strings (#646, #691, #682, #681, #631).
- Download the diagnostic report on a phone by QR code or a typed address and code, keep the phone page answering behind idle connections, show connection recovery tips and a Bluetooth-off message, and fix wireless CarPlay on MIUI 13 (#686, #687, #685, #677, #679, #673).
- Set BYD navigation audio defaults on a first setup, add an optional album-artwork card on the dashboard map, record why the car hotspot could not be started, and fall back to the default Bluetooth adapter (#656, #660, #667, #641).

See [0.2.19 release notes](docs/RELEASE-NOTES-0.2.19.md) for contribution links and limits, and [validation](docs/VALIDATION.md) for checks. Full-release vehicle acceptance is not claimed.

# DiPlay 0.2.18 — 2026-10-11

- Keep wired sessions running when a USB read finishes as DiPlay stops waiting for it, start wired CarPlay on Android 7.1 head units, when a head-unit USB audio driver holds the iPhone, and without a VPN dialog over approved network ADB (#625, #614, #618).
- Stop discarding music packets after a 10 ms wait, and log the /feedback position against the received audio (#618, #625).
- Show the real connection stage in every app language, stop with a clear cause when a head unit's Bluetooth cannot reach the iPhone, and find the connected iPhone through sink-role Bluetooth profiles (#624, #590, #585).
- Wheel next/previous on the CarPlay screen without the wheel-key service, Geely/Lynk `geely_fx11` wheel keys and Siri, wheel-key service restore retries, and next/previous to answer or decline with CarPlay call keys (#600, #626, #622, #625).
- Settings backup and restore from a phone, an installer choice for updates, and About inside Settings (#598, #593, #597).
- Experimental, off-by-default options: Harman full screen with 32-bit x86 libraries, square corners, clearer navigation voice over USB, MediaTek low-latency decoding, a media-key audio focus opt-out, car phone audio for calls, a cluster speedometer and FCE cluster guidance (#613, #596, #622, #608, #615, #595, #607, #599).

See [0.2.18 release notes](docs/RELEASE-NOTES-0.2.18.md) for contribution links and limits, and [validation](docs/VALIDATION.md) for checks. Full-release vehicle acceptance is not claimed.

# DiPlay 0.2.17 — 2026-10-10

- Keep wired sessions running after a damaged NCM block, retry identification without unsupported CarPlay messages for older iOS, recognize the Android 10+ and Chinese USB permission prompts, explain refused wired mode switches and retry NCM interface claims (#575).
- Add an iPhone charging choice for wired USB: Normal 2.4 A, Reduced 1.5 A or Low 0.5 A (#583).
- Recommend the built-in car hotspot, and pause the car's Wi-Fi network search during Wi-Fi Direct on Android 7.1 and later when network ADB is approved (#570).
- Record the head-unit microphone for app voice notes and clock Opus 16 kHz microphone packets at 16 kHz (#548, #547).
- Check daily for updates with an Update available notice, recognize the DiLink generation from the controller version, and save Android 9 reports to Download/DiPlay (#488, #531, #541).
- Add album-cover ambient lighting and fix saving ambient settings on hotfix firmware; add experimental BYD call popup hiding and external controller keys (#537, #550, #539, #549).

See [0.2.17 release notes](docs/RELEASE-NOTES-0.2.17.md) for contribution links and limits, and [validation](docs/VALIDATION.md) for checks. Full-release vehicle acceptance is not claimed.

# DiPlay 0.2.16 — 2026-10-09

- Send the Siri and call microphone on Android 7.1–9 head units without an Opus encoder through a bundled software Opus encoder, and offer Opus only when it can be encoded; accepted on a BOS Mini A1 (Android 9) with an iPhone 12 on iOS 27 (#468, #483).
- Fix wired NCM receive framing and Android 8 USB reads, and retry rejected large USB reads at smaller sizes (#478, #495).
- Refresh hotspot addresses after a first wireless timeout, request Android 17 local-network permission, handle missing VPN authorization screens and add WPA3 car-hotspot security (#474, #465, #517, #501).
- Add experimental Low-latency decoding and Direct video output, an FPS counter, a hardware low-latency Smooth video decoder and bounded video backlog recovery (#496, #456, #347).
- Add inline Settings search, confirm before the quick menu discards staged changes, allow turning off the swipe-down gesture, and refine Settings layout and reconnect prompts (#450, #500, #487, #486, #482, #490, #491).
- Place the dashboard car marker with 1% sliders, give the small-window turn card its own placement, theme the cluster waiting screen, show the full DiLink 3 arrival time, declare initial appearance and add side-panel resizing (#494, #493, #481, #458, #346, #480).
- Add experimental, off-by-default car Bluetooth pause, music-following ambient lighting, navigation wheel volume and a Platform 21 instrument route; refine call echo alignment, buffered-audio pacing and audio diagnostics (#307, #345, #344, #348, #421, #484, #499).

See [0.2.16 release notes](docs/RELEASE-NOTES-0.2.16.md) for contribution links and limits, and [validation](docs/VALIDATION.md) for checks. Full-release vehicle acceptance is not claimed.

# DiPlay 0.2.15 — 2026-10-08

- Lower the minimum to Android 7.1/API 25 with compatibility fallbacks; Android 7.1–8.1 vehicle validation remains pending (#407).
- Add the first-launch DiLink setup guide and manual GitHub update checks in About (#416, #413).
- Add Light/Dark/Auto app appearance and refine compact layouts, fullscreen handling, Language and About navigation (#422, #420).
- Recover the music prebuffer after underruns, including corrected retained-audio accounting, and supply a main-decoder operating-rate hint with fallback (#401, #417).
- Add Wi-Fi Direct automatic band choices and optional selected-iPhone Bluetooth launch; experimental Bluetooth audio remains off by default (#432, #439).
- Correct square-canvas physical dimensions, refine turn-card placement to 1% steps and add optional small-window marker layouts with experimental Auto following (#404, #440, #438).
- Add explicit experimental ADB boot-start repair and correct Ukrainian wording (#441, #399).

See [0.2.15 release notes](docs/RELEASE-NOTES-0.2.15.md) for contribution links and limits, and [validation](docs/VALIDATION.md) for checks. Full-release vehicle acceptance is not claimed.

# DiPlay 0.2.14 — 2026-10-07

- Group Settings by driver goal with search, adaptive layouts, quick controls and reconnect notices (#369).
- Add an independent Interface size control, preserving CarPlay geometry and following real density/window changes (#378).
- Add a default automatic-connection choice, scheduled day/night mode and launcher return to active CarPlay (#373, #365, #376).
- Improve custom car-button image selection and clarify the main app's source-build instructions (#364, #377, #374).
- Repair the captured USBMUX diagnostic trailer, wake drained Bluetooth receive queues and retry explicitly rejected large USB reads once at 16 KiB; improve stream diagnostics (#362).
- Select compatible video output without window hardware acceleration; use Android video decryption when available and retain a fallback (#362, #332).
- Add default-off experimental Smooth video pacing with explicit latency/picture-adjustment limits (#367).
- Preserve usable hotspot interface addresses and authenticated Bluetooth control on the observed rendered-session handoff fallback (#394, #396).
- Add configurable steering-wheel Siri, bounded microphone-source fallback and optional audio-focus handling (#360, #371, #339).
- Repair BYD call-watcher/audio-status behavior and add opt-in, default-off experimental software call echo cancellation and voice filtering (#370).
- Preserve artwork proportions, correct system-bar-aware split/rotation geometry and recognize the specifically observed 1280×480 DiLink 3 cluster surface (#375, #389, #388).

See [0.2.14 release notes](docs/RELEASE-NOTES-0.2.14.md) for all 20 contribution links, credits and limitations. Android 9/API 28 remains required. See [validation](docs/VALIDATION.md) for measured checks; complete-release vehicle acceptance is not claimed.

# DiPlay 0.2.13 — 2026-10-06

- Enable the legacy Android 9 Wi-Fi Direct group path with generated credentials and serialized ownership/cleanup; requested frequency remains unverified on Android 9 (#282).
- Prefer current IPv4 hotspot endpoints, preserve scoped IPv6 fallback, and refine Auto channel priorities beside a 5 GHz station without guaranteeing a band (#283, #309).
- Avoid unused Android NSD and USB-service dependencies for wireless startup; retain only rendered sessions on the guarded handoff fallback (#313, #300, #258).
- Add explicit experimental hotspot join Check/Apply/Restore on eligible Android 13+, user-configured 5 GHz hotspots, with complete private recovery state and no automatic mutation (#251).
- Switch wireless to USB within the host activity, verify requested permissions independently, preserve other accessibility services and cancel stale permission work (#268).
- Preserve validated USBMUX payload replies with narrow four-byte trailer recovery (#298).
- Add optional live dock/split-screen areas, square-canvas screen rotation and the selected-decoder square check; add a default-off experimental side panel (#246, #277, #284, #245).
- Preserve DiLink 4 native casting mode, offer pre-connection calibration and apply live cluster picture adjustments (#260, #265).
- Retain a recent dashboard turn card only across wireless replacement within its stale window; add a Smaller map choice (125%) and the checked DiLink 3 full-then-half projection sequence with compensation (#304, #306, #296).
- Restore battery reads when only sys.car.protocol is populated and recover eligible unbound wheel services using already-authorized ADB (#285, #297).
- Add independent default-off experimental DiLink 3 call keys and dashboard calls, with initialized watcher readiness, unique ownership, pristine-safe cancellation and retryable dirty cleanup; target-car acceptance remains requested (#243).
- Correct the observed 24 kHz Siri microphone RTP clock while retaining 48 kHz for telephony/unobserved formats; add bounded, default-off experimental AAC-LC buffered music and single-session renderer ownership (#295, #308).
- Set TCP_NODELAY on the touch event channel; contributor latency observations remain device-specific (#311).
- Improve full-size multi-window home/settings appearance, ambient-setting visibility and shared menu persistence; add main-settings car-button customization (#252, #239, #281, #302).
- Add light waiting/cluster placeholders and a 300 ms cluster fade; the main waiting screen follows CarPlay day/night mode (#305, #317).
- Add Traditional Chinese (Taiwan) as the seventh app language, preserve explicit script selection and correct Simplified Chinese hotspot wording (#314, #286). The release website also gains a Traditional Chinese edition.
- Retain the multilingual website groundwork, add the smooth-wireless guide and make buffered-ownership tests deterministic without runtime/API changes (#240, #310, #312).

See [0.2.13 release notes](docs/RELEASE-NOTES-0.2.13.md) for all 35 contribution links, credits, experimental settings, compatibility limits and diagnostic export steps. Final exact-release validation is recorded in [VALIDATION](docs/VALIDATION.md). This remains a public preview; no fresh complete-release vehicle test is claimed.

# DiPlay 0.2.12 — 2026-10-04

- Add Existing Wi-Fi / Same LAN wireless CarPlay with scoped IPv4/IPv6 discovery and network-change cleanup (#223).
- Wait for a stable car-hotspot interface and recover bounded wireless attempts when no AirPlay TCP follows StartSession (#229); add observed-state, authorized-ADB hotspot fallback on firmware exposing supported commands (#235).
- Improve Apple USB attach matching and narrowly scoped optional USB-prompt assistance (#170, #224).
- Pause Android 10 station scans during eligible hotspot/P2P sessions, preserving Same LAN, with controller leases and durable retryable restoration (#225).
- Improve split-screen, launcher cards, short-screen preparation and virtual cluster/floating-map geometry (#171, #172, #181).
- Add independent system-bar controls and correct in-session save/cancel and Local/USB-CH341 authentication selection (#191, #194).
- Add system, light-sensor, day and night CarPlay appearance modes, richer custom turn cards, and live main-video picture controls (#178, #193, #211).
- Offer custom integer resolution from 30% to 160%, with shared limits, correct 30%/160% labels and decoder/canvas capability fallback; refresh connection settings on resume (#179, #230, #196).
- Reconcile opt-in DiLink 4 cluster routing/calibration into one decoder owner, retain verified HUD gates, and journal exact stock-map holds and recovery (#213, #187).
- Add DiLink 3 guidance text and projection-display support with committed recovery before mutation, partial-setup compensation and retryable stock restoration (#182).
- Add opt-in wheel map zoom and main-screen joystick while preserving press/release and call behavior; reject stale queued work across phone/screen changes (#214, #231).
- Switch supported dashboard contents live using actual delivery and safely retained paused choices; preserve selection across stream/phone replacement (#232).
- Add a five-second dashboard-song-on-change window with timer invalidation, and retain album art while the next transfer is pending (#215, #228).
- Export reports through Downloads, document picker, app-external or private fallback storage, with explicit View/Share actions (#185, #219).

See [0.2.12 release notes](docs/RELEASE-NOTES-0.2.12.md) for the complete corrections, hardware evidence and issue-reporting steps. This remains a public preview; no fresh end-to-end vehicle test of the complete repaired release is claimed.

# DiPlay 0.2.11 — 2026-10-03

- Add preferred Wi-Fi Direct channel selection for the next connection; Auto remains the default, and manual channel rejection/mismatch reports an error (#175).
- Add a movable custom dashboard turn card with 2% position steps; leave unknown arrows blank and clear expired guidance (#155).
- Offer two-, three- or four-finger settings swipes, keeping three as the default (#156).
- Add opt-in read-only legacy vehicle-data detection while preserving default DiLink 5.0 mode; reject unaccepted/stale probe publication and fix accepted-battery lock ordering (#158, integrated through #173).
- Keep wireless location/vehicle data on its runtime Wi-Fi link and defer parked-video decisions until SETUP/event readiness (#157).
- Add optional automatic car-hotspot startup, off by default, with verified own-package authorization and unified vehicle settings (#164/#173).
- Support Android TV/remote controls while preserving head-unit touchscreen Back and absolute knob X/Y; keep its workflow source-only (#146).
- Retain artists across partial title updates and publish song metadata/artwork only when changed (#161, #162).
- Correct Android 9 audio API use, release failed codecs, reconnect with settled geometry/readiness, and require own-app VPN scope (#168 and local corrections).
- Add one guarded Auto-mode API 29 P2P recovery for the exact reported pre-create Builder error, plus bounded wireless/media/theme/own-app-exit diagnostics without payload recording or automatic uploads.

See [0.2.11 release notes](docs/RELEASE-NOTES-0.2.11.md) for requirements, device-test limits and fresh-report guidance. Preferred channel selection does not establish stutter as fixed; Qin Plus, Siri, iOS 15 and day/night reports remain under investigation. Android 9 is still the minimum; Wi-Fi Direct needs Android 10+.

# DiPlay 0.2.10 — 2026-10-03

- Publish CarPlay song metadata, position and artwork to Android media sessions; bound artwork queues and reject stale work across sessions (#82).
- Preserve normal USBMUX frames while handling narrowly validated handshake padding (#114); let USB connect without saved wireless-hotspot credentials (#130).
- Handle unknown reported Wi-Fi Direct security types, retry busy channels and allow bounded 5 GHz fallback (#121).
- Select an available AirPlay port and advertise it over Bonjour and wired/wireless iAP2; close sockets on failed setup/notification (#143).
- Enable available platform echo cancellation and noise suppression for calls, restoring the previous mode afterward (#116).
- Detect BYD CAN/CANFD battery protocols and clear unsupported/stale readings (#123).
- Add a saved show/hide setting for the home-screen dashboard-map mirror (#133).
- Improve optional parked video with seeking and ten-second skip controls; validate media URLs and redirects (#129).
- Extend Ukrainian translations, including the new map-mirror setting (#128 and release localization).
- Add bounded anonymous Bluetooth/USB/boot and microphone capture/encode/send diagnostics to exported reports; omit audio and packet contents.

See [0.2.10 release notes](docs/RELEASE-NOTES-0.2.10.md) for contributor credits, requirements and validation limits. Android 9 remains the minimum supported version.

# DiPlay 0.2.9 — 2026-10-02

- Follow BYD head-unit day/night changes while CarPlay is visible, including firmware that does not reliably deliver Android configuration callbacks.
- Restore media and navigation audio stream selection to 0–20 and inherit older saved navigation settings when no new selection exists. Vendor-specific outputs depend on head-unit support.
- Keep CarPlay connected through normal surround-view window changes, preserving video proportions and touch alignment. A connection started in a narrow camera window reconnects once when the window grows to restore the full-screen canvas.
- Add Ukrainian to the app language picker, Android app-language settings, and website. Correct its audio help to describe streams 1–20.
- Add an optional CarPlay song title, artist, and play/pause display on the BYD instrument cluster, using the existing network ADB connection.
- Add a CarPlay navigation widget for launchers that host standard Android widgets, with the next turn, road, distance, arrival information, and song. Clear expired guidance and explicitly cleared song titles.
- Add an optional floating copy of the dashboard map on the centre screen, with drag, pinch-to-resize, and tap-to-open controls. Requires permission to draw over other apps; Usage Access restricts it to home screens.
- Fix floating-map resizing on head units that ignore small pinch gestures.
- Let compatible launchers embed the live dashboard map on Android 11 and newer. Sharing is off by default; turning it off closes existing shared map views.
- Add map-host and DiPlay Home sample apps for developers. DiPlay Home combines the live map, standard Android widgets, a clock, and an app list; sample builds, lint, and Home back-navigation tests are checked in CI.
- Leave the GPS course empty when its direction is unknown, instead of reporting north. Valid GPS directions are preserved.
- Thanks to @lpcheng1208 for PRs [#71](https://github.com/shihabal3amri/DiPlay/pull/71), [#88](https://github.com/shihabal3amri/DiPlay/pull/88), and [#89](https://github.com/shihabal3amri/DiPlay/pull/89).
- Thanks to @romanchukg-cloud for PRs [#93](https://github.com/shihabal3amri/DiPlay/pull/93), [#101](https://github.com/shihabal3amri/DiPlay/pull/101), [#105](https://github.com/shihabal3amri/DiPlay/pull/105), [#106](https://github.com/shihabal3amri/DiPlay/pull/106), [#107](https://github.com/shihabal3amri/DiPlay/pull/107), [#108](https://github.com/shihabal3amri/DiPlay/pull/108), and [#109](https://github.com/shihabal3amri/DiPlay/pull/109).

See [0.2.9 release notes](docs/RELEASE-NOTES-0.2.9.md) for the merged changes and validation limits.

# DiPlay 0.2.8 — 2026-09-30

- Keep iPhone location reporting active across the wireless Bluetooth-to-Wi-Fi CarPlay handoff; limit location updates to one per second on wireless and USB.
- Add optional ADB wheel-speed and gear reporting for iPhone dead reckoning when GPS is unavailable. Tunnel use has not yet been verified.
- Add optional iOS 27 video playback on the car screen while parked, with iPhone, touchscreen and steering-wheel controls; close playback when leaving P.
- Explain unsupported DRM-protected video such as Apple TV+, which requires a licensed FairPlay receiver.
- Improve playback error reporting and preserve CarPlay when the head unit cannot play a video.

# DiPlay 0.2.7 — 2026-09-29

- App interface in English, Simplified Chinese, Arabic, Russian and Spanish; synchronized Android app-language settings.
- Steering-wheel media controls and long-press Siri on supported BYD firmware while CarPlay is on screen.
- Dashboard display choices: map, turn card, or both; corrected dashboard keyframe recovery.
- Optional ADB feature on supported DiLink 5.0: pause the dashboard map stream when its display mode hides the map.
- Optional ADB battery reporting for Apple Maps, with warning threshold, charging-connector selection and a checked reconnect action.
- Audio playback reliability fixes and clearer dashboard settings.
- Clarify the BYD-only support scope on the README and all five website editions.

# 0.2.0 — BYD navigation and connection improvements

- Standalone windshield HUD arrows, distance and street names on the verified DiLink5.1 firmware; no ADB, root or computer helper.
- Retain contributor cluster/SOME-IP navigation, route parsing, BYD CarPlay icon and display-size presets.
- Fix Car hotspot startup by using scoped IPv6 when available and binding discovery/probing to the AP interface. Physically confirmed on the development car.
- Drain asynchronously decoded audio during packet gaps and rebuild the music buffer after starvation. Wi-Fi Direct is much better in the user retest; occasional audio cutouts remain for a later version.
- Preserve bounded music-buffer choices, USB read improvements and decoder recovery; fix USB request/close races and keep vendor output outside phone callbacks.
- Save audio/video/receive timing and discovery diagnostics without road names or protocol payloads.
- HUD cleanup on normal end/disconnect/off/stale input; interrupted sessions recover on the next app launch. Force-stop may leave guidance visible until reopening.
- Thanks to @romanchukg-cloud and @georgiyrr for PR #3 and vehicle testing.

# 0.1.0 release restored — 2026-09-25

- Rebuilt and signed the APK locally with explicitly supplied runtime authentication assets.
- Restored release downloads; no app behavior or version-code change from 0.1.0.
- Accessory identity remains in the APK only. No credential files enter Git or the source archive.
- Retained generated test identities and public-source credential checks.
- Source/CI builds omit runtime identity assets by default; local packaging requires an explicit external directory.

# Source reset — 2026-09-25

- Withdrew the 0.1.0 APK and removed its release tag.
- Reset the public branch after preserving restricted local incident records.
- Removed static synthetic test private keys; generate test identities at runtime.
- Removed automatic private-asset packaging and disabled the old release build script.
- Added a build guard rejecting credential asset files.
- Replaced the download site with a five-language suspension notice.

The APK was subsequently rebuilt and restored as described above. Existing copies cannot be recalled by a Git history reset.
