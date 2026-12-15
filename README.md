# WaveBridge

English | [Русский](README.ru.md)

WaveBridge streams Android phone system audio, album artwork, synchronized lyrics, and remote playback controls to Android TV over local Wi-Fi, Ethernet (TCP port `47820`), or Bluetooth RFCOMM. To stream from a computer or handheld PC to the same TV receiver, use [WaveBridge Desktop](https://github.com/NaomizChill/WaveBridge-Desktop) (Windows, Linux / SteamOS, and experimental macOS).

[![Android 10+](https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84?logo=android&logoColor=white)](phone-sender/build.gradle.kts)
[![Release v1.1.0](https://img.shields.io/badge/Release-v1.1.0-1f6feb)](CHANGELOG.md)
[![License Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue)](LICENSE)

Status: `v1.1.0`, actively maintained, verified on Pixel 9 Pro, Xiaomi Mi 9 (Android 16 + Shizuku), and RockTek RT-G2 Next (Android TV 14). WaveBridge streams audio and media metadata only; use Google Cast if you need screen or video casting. Release history is in [CHANGELOG.md](CHANGELOG.md).

## Why WaveBridge instead of Bluetooth Audio or Google Cast

| Capability | WaveBridge | Standard Bluetooth A2DP | Google Cast |
| --- | --- | --- | --- |
| Audio transport | Wi-Fi / LAN Opus (`128`, `192`, `256 kbps`) or `1536 kbps` lossless 16-bit 48 kHz PCM, with BT fallback | Lossy Bluetooth codec recompression (many Android TVs lack an A2DP sink) | App-controlled stream handoff or full-screen mirror |
| Video lip-sync | `40 ms` jitter target (`10 ms` PCM frames) over Wi-Fi / LAN, `60 ms` (`20 ms` Opus) on Bluetooth, with `-20` to `+160 ms` manual offset (resulting target clamped at `20 ms` min) | Higher A2DP buffering delay on standard receivers | App-managed Cast buffer delay |
| App coverage | Playback capture via `MediaProjection` or privileged Shizuku `AudioPolicy`, with `All media`, `Selected only`, or `Exclude apps` per-app filtering | System-wide audio | Requires Cast SDK support in each app |
| Lyrics and TV DSP | Embedded and LRCLIB synced lyrics with manual track search, 4 preset + 5-band custom EQ, Mono, L-R Balance, Auto-Leveler, Loudness, 3:1 Night DRC | None | None |
| Network boundary | TV TCP server restricted to local subnets, TOFU prompt, `HMAC-SHA256` pairing, and optional QR quick-connect | Local radio link | Cast discovery and app-specific Cast receiver sessions |

## Install & Auto-Updates (GitHub Releases, Obtainium, IzzyOnDroid)

Download and install both companion APKs from [GitHub Releases](https://github.com/NaomizChill/WaveBridge/releases) on Android 10+: `phone-sender-release.apk` on your phone and `tv-receiver-release.apk` on Android TV / Google TV. If you also stream from a PC or Steam Deck, install `tv-receiver-release.apk` on your TV and get the desktop client from [WaveBridge Desktop](https://github.com/NaomizChill/WaveBridge-Desktop) (Windows, Linux / SteamOS, and experimental macOS).

- Both apps include a built-in GitHub Releases update checker (daily auto-check can be turned off, with an optional pre-release toggle) that verifies allowlisted GitHub HTTPS download URLs, `packageName`, a strictly higher `versionCode`, and a matching SHA-256 signing certificate before installing.
- To track releases automatically in [Obtainium](https://obtainium.imranr.dev/), add `https://github.com/NaomizChill/WaveBridge` as a GitHub source and set the APK asset filter to `phone-sender-release\.apk` on your phone or `tv-receiver-release\.apk` on TV.
- For IzzyOnDroid and F-Droid-style catalogs, release APKs set `dependenciesInfo` to `false` to omit Google's encrypted dependency metadata block, ship without Google Play Services or MLKit binaries, and include Fastlane metadata under `fastlane/metadata/android/`.

## Quick start on phone and TV

1. Download and install `phone-sender-release.apk` on your phone (Android 10+) and `tv-receiver-release.apk` on Android TV (Android 10+).
2. Launch WaveBridge TV first: the D-pad `TV Permissions` checklist explains each item. Wi-Fi / LAN playback works with no runtime permissions, Bluetooth and Notifications can be requested together via `Grant all needed` (or skipped with `Wi-Fi only (skip)`), and unknown-app install access uses a per-row `Allow installs` button for future in-app updates. After setup, the idle screen displays the device name, `IP:47820` address, and a `wavebridge://connect` QR code for both the phone app and [WaveBridge Desktop](https://github.com/NaomizChill/WaveBridge-Desktop).
3. Open WaveBridge on your phone. If router client isolation blocks mDNS, tap `Scan TV QR` in the connection card. If you use [Shizuku](https://shizuku.rikka.app/), authorize access from `Silent Phone (Shizuku)` and tap `Grant all permissions via Shizuku`: it grants runtime permissions (`Microphone`, `Bluetooth`, `Notifications`), unlocks `ACCESS_RESTRICTED_SETTINGS`, enables Notification Listener access, adds the battery exemption, and attempts to enable Accessibility volume keys (if your ROM blocks shell Accessibility writes, turn on Accessibility manually once restricted settings are unlocked).
4. Without Shizuku, grant permissions manually from the phone checklist. On Android 13+ sideloaded installs, open `Settings -> Apps -> WaveBridge -> ⋮ -> Allow restricted settings` before turning on Notification Access or the volume-key service. Standard `MediaProjection` keeps local phone speakers active alongside the TV.
5. Optionally filter captured apps (`All media`, `Selected only`, `Exclude apps`), add the `1×1` WaveBridge toggle widget, or tap `Pin TV shortcut`, then tap `Stream audio to TV`. On the first Wi-Fi / LAN connection, accept the 10-second `Allow & trust` prompt on the TV.

## Screenshots

| Phone Sender | TV Idle / Pairing |
| :---: | :---: |
| ![Phone home screen while streaming](docs/screenshots/phone-home-streaming.png) | ![TV idle screen showing Bluetooth and LAN endpoints](docs/screenshots/tv-idle-ready.png) |

| TV Music Player | TV Synced Lyrics |
| :---: | :---: |
| ![TV player with cover-derived dark theme and spectrum bars](docs/screenshots/tv-player-music.png) | ![TV player showing synced LRCLIB lyrics and offset controls](docs/screenshots/tv-player-lyrics.png) |

| TV Quick Settings | TV Playback History |
| :---: | :---: |
| ![TV D-pad Quick Settings drawer](docs/screenshots/tv-quick-settings.png) | ![TV 50-track history overlay with album thumbnails](docs/screenshots/tv-history.png) |

## Build, test, and install

Prerequisites: JDK 17 and Android SDK Platform 36 (`platforms;android-36`, `build-tools;36.0.0`, `compileSdk = 36`, `targetSdk` 35 on phone and 34 on TV).

Run unit tests, Robolectric Compose UI tests, Android Lint, and debug APKs using the CI commands:

```bash
./gradlew :shared:test :tv-receiver:testDebugUnitTest :phone-sender:testDebugUnitTest
./gradlew :phone-sender:lintDebug :tv-receiver:lintDebug
./gradlew :phone-sender:assembleDebug :tv-receiver:assembleDebug
```

Build R8-minified local benchmark APKs (debug-signed, no release keystore needed):

```bash
./gradlew :phone-sender:assembleBenchmark :tv-receiver:assembleBenchmark
```

Generate JaCoCo coverage reports across all three modules:

```bash
./gradlew -PenableCoverage=true :shared:jacocoTestReport :phone-sender:jacocoDebugUnitTestReport :tv-receiver:jacocoDebugUnitTestReport
```

### Signed release builds and in-place upgrades

Both `:phone-sender:assembleRelease` and `:tv-receiver:assembleRelease` require a persistent release signing key so future releases install over existing apps and keep permissions, Accessibility settings, and trusted-device pairing intact.

1. Generate or point to a `.keystore` file outside the repository, then copy [keystore.properties.example](keystore.properties.example) to `keystore.properties` (gitignored) and fill in `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`. CI builds can instead supply `WAVEBRIDGE_KEYSTORE_PATH`, `WAVEBRIDGE_KEYSTORE_PASSWORD`, `WAVEBRIDGE_KEY_ALIAS`, and `WAVEBRIDGE_KEY_PASSWORD` environment variables.
2. Build both signed release APKs:

```bash
./gradlew :phone-sender:assembleRelease :tv-receiver:assembleRelease
```

Outputs land at `phone-sender/build/outputs/apk/release/phone-sender-release.apk` and `tv-receiver/build/outputs/apk/release/tv-receiver-release.apk`. When cutting a new release for existing installs, keep the same keystore certificate and increment `versionCode` in both [phone-sender/build.gradle.kts](phone-sender/build.gradle.kts) and [tv-receiver/build.gradle.kts](tv-receiver/build.gradle.kts).

Tagged pushes matching `v*` trigger [.github/workflows/android-release.yml](.github/workflows/android-release.yml), run tests, lint, and signed release builds using repository secrets (`WAVEBRIDGE_KEYSTORE_BASE64`, `WAVEBRIDGE_KEYSTORE_PASSWORD`, `WAVEBRIDGE_KEY_ALIAS`, `WAVEBRIDGE_KEY_PASSWORD`), and attach both APKs to the GitHub Release.

## Audio pipeline

```mermaid
flowchart LR
    A["Phone Capture<br/>Shizuku AudioPolicy or MediaProjection<br/>48 kHz Stereo 16-bit PCM"] --> B["Encoder & DTX<br/>Opus 20 ms or Raw PCM<br/>-69 dBFS Silence DTX"]
    B -->|"Wi-Fi / LAN :47820<br/>HMAC-SHA256"| C["TV JitterBuffer<br/>Music 160 ms / Video 40 ms<br/>Drift & Burst Control"]
    B -->|"Bluetooth RFCOMM<br/>Fallback & Handover"| C
    C --> D["PCM DSP & AudioTrack<br/>EQ, Mono, Balance, Auto-Leveler, DRC<br/>TOSLINK 45 s Keep-Alive"]
```

On the phone, WaveBridge captures 48 kHz stereo 16-bit PCM. With Shizuku, `AudioPolicy` + `AudioMix` captures audio silently and mutes the phone speakers; otherwise, Android `MediaProjection` captures playback while leaving the speakers active. Frames pass through a `-69 dBFS` silence detector with a `1.8 s` active silence holdover, `400 ms` call-pause holdover, and `200 ms` DTX heartbeats. Audio encodes into Opus at `128`, `192`, or `256 kbps`, or streams as `1536 kbps` raw PCM using `20 ms` frames in Music Lossless mode over Wi-Fi / LAN and `10 ms` frames in Video mode.

If Wi-Fi / LAN (`47820`, advertised over mDNS as `_wavebridge._tcp.` and via QR deep link) is unavailable when connecting, `Auto (LAN first)` falls back to Bluetooth RFCOMM (`WaveBridgeAudio`) and upgrades to TCP once the receiver returns a reachable LAN IP during handshake, swapping the active socket without dropping the session.

On the TV, an ordered adaptive jitter buffer absorbs Wi-Fi bursts up to `380 ms` in Music mode while gating false crystal-drift triggers on burst arrivals. In Video mode, the base target is `40 ms` over Wi-Fi / LAN or `60 ms` over Bluetooth, with a `-20..+160 ms` manual lip-sync offset clamped to a `20 ms` minimum floor. Audio then runs through the DSP stage before writing to `AudioTrack`: gain, 4 presets, and a 5-band `60 Hz / 230 Hz / 910 Hz / 3.6 kHz / 10 kHz` custom equalizer with live glitch-free updates and auto-headroom scaling, plus Mono fold-down, L-R Balance, noise-gated Auto-Leveler, Loudness, 3:1 Night DRC, soft limiter, and a 12-band FFT spectrum. An optional `45 s` silent keep-alive keeps external TOSLINK AV receivers from sleeping between tracks.

## Modules and features

The repository has three Gradle modules configured for Android SDK 36 (`minSdk = 29`, Java 17):

- `:shared` holds the `'WB' v1` binary framing codec (backward-compatible with `v1.0.0`), `SourcePlatform` / `SourcePlatformKind` sender identifiers in `HelloPayload` (`ANDROID`, `WINDOWS`, `STEAMOS`, `LINUX`, `MACOS`, and `UNKNOWN` fallback), `WaveBridgeConnectUri` deep link validation, Challenge-Nonce `HMAC-SHA256` protocol helpers, `AdaptiveJitterBuffer`, `PcmDspPipeline`, `SpectrumAnalyzer`, `LrcParser`, `GitHubOtaClient`, `DeviceArbitrationStateMachine`, and cover palette and waveform math.
- `:phone-sender` runs the foreground capture service (holding `WIFI_MODE_FULL_HIGH_PERF` in Music mode during screen-off streaming), `ShizukuAudioUserService` (silent audio capture, permission setup, and silent OTA installs), `PhoneTransportManager` (sending `SourcePlatform.ANDROID` in initial and handover `HELLO` frames), per-app UID capture filtering (`All media`, `Selected only`, `Exclude apps`), and per-TV saved audio/sync profiles. It also includes the `Camera2` + ZXing Core QR scanner (`wavebridge://connect`), `1×1` home toggle widget (`WaveBridgeWidgetProvider`), per-TV pinned shortcuts (`TvShortcutHelper`), `MediaSession` and `MediaStyle` notification monitor, LRCLIB lyrics fetcher with candidate search (`Choose another`), `Audio to TV` Quick Settings tile (`WaveBridgeTileService`), optional Auto-DND controller, 13-locale adaptive UI (`MainActivity`), and GitHub OTA updater.
- `:tv-receiver` runs the RFCOMM and Wi-Fi / LAN TCP server (`WIFI_MODE_FULL_HIGH_PERF` in active Music sessions), D-pad `TV Permissions` checklist, idle-screen LAN QR connect and donation QR modals, and Trust-on-First-Use pairing store with one-tap trust reset. `TvSourceDeviceUi` maps each sender's `sourcePlatform` (`Android`, `Windows`, `Steam Deck`, `Linux`, `macOS`, or generic fallback) to its own icon, fallback device/stream titles, OLED ambient labels, `MediaSession` fallback title, foreground notification text, empty lyrics hint, and return-audio controls. Audio playback uses the Opus/PCM decoder and `PcmOutputEngine`, paired with persistent 50-track history (`TvHistoryStore`), an animated D-pad player with lyrics font sizing (`Compact` / `Normal` / `Large`), `WaveBridge Settings` drawer UI, `#000000` OLED ambient clock, and D-pad OTA update dialog.

Playback and control details:

- Lyrics priority reads embedded track metadata or notification extras first and falls back to LRCLIB automatically when `Auto-fetch LRCLIB` is enabled. On the phone, `Choose another` queries `/api/search` so you can pick an alternate synced or plain match; TV playback has `-0.5 s`, `0.0 s`, and `+0.5 s` offset chips, pauses auto-scroll for `4.5 s` during manual D-pad browsing, and supports line clicks or D-pad center seeking.
- Phone controls also let you switch the TV directly to the OLED ambient clock and set or clear the TV sleep timer (`Off` / `15` / `30` / `60 min`) with live remaining time.
- Localization: both apps support 13 languages (`en`, `ru`, `es`, `zh-rCN`, `de`, `ja`, `fr`, `ko`, `zh-rTW`, `it`, `pt`, `pt-rBR`, `pl`: English, Russian, Spanish, Simplified and Traditional Chinese, German, Japanese, French, Korean, Italian, Portuguese, Brazilian Portuguese, and Polish), selectable in Android 13+ system app language settings.
- Playback history keeps up to `50` deduplicated entries on TV disk (`history.json` and `96 px` JPEG thumbnails in `thumbs/`) and has a `Clear` button in the History overlay.
- Output volume supports `Stream Gain (Optical)` (`-48 dB` to `0 dB` software gain for fixed optical or HDMI outputs) and `TV System (CEC)` (`STREAM_MUSIC` hardware steps). Pressing `Return to phone` on the phone card, or using the source-aware return button on the TV player toolbar and inside `WaveBridge Settings` (for example `Return audio to phone` / `Audio to phone` on Android, or the matching labels for PC, Steam Deck, Linux, and Mac), stops TV playback and returns audio to the sender.
- Optional background volume keys rely on `WaveBridgeVolumeAccessibilityService`, which sets `android:canRetrieveWindowContent="false"`, subscribes to no UI events (`accessibilityEventTypes=""`), and intercepts `KEYCODE_VOLUME_UP`, `KEYCODE_VOLUME_DOWN`, and `KEYCODE_VOLUME_MUTE` only while streaming with background volume keys enabled, even when another foreground app such as YouTube or Spotify is visible.

## Security and device pairing

- The TV TCP server accepts connections only from local subnet IPv4/IPv6 addresses (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, link-local `169.254.0.0/16` / `fe80::/10`, loopback, IPv6 site-local `fec0::/10`, and IPv6 ULA `fc00::/7`).
- New LAN senders with no stored pairing credential trigger a 10-second TV D-pad prompt (`Allow & trust` / `Reject`); existing trusted owners stay intact unless replaced. Approved pairs store a 256-bit secret and verify later reconnects and BT-to-LAN handovers with single-use challenge-nonce `HMAC-SHA256`.
- Only one phone owns TV audio output at a time. A second connecting phone waits in `STANDBY_BUSY` until the owner confirms or declines a 10-second takeover prompt on TV (or auto-preempts if the active stream has been idle/silent for 15 seconds).

## License

WaveBridge is licensed under the [Apache License 2.0](LICENSE).

## Support

WaveBridge is free and open-source under the Apache 2.0 license, with all features available on GitHub and no paid tiers or subscriptions. Donations are voluntary and do not unlock extra features. Boosty and the TON / TRC-20 / EVM addresses below are also available in the in-app Support screen; Solana and Bitcoin are listed here for convenience:

- [Boosty](https://boosty.to/naomizchill/donate) (Russian and international bank cards)
- `USDT (TON)`: `UQAyh3wO7iAn1MkhcXERYfufDBTmdss7FQ5csYd5eaLbsLo8`
- `USDT (TRC-20)`: `TDdLtWSE21d9GDFJxrbos5vo1cLZdHSZYi`
- `USDT / USDC / ETH (Ethereum, Arbitrum, Base, Polygon, BNB)`: `0xFe6107503800e2CdCa2f3f4353AF7B326E415A70`
- `Solana (SOL / USDC)`: `9L1nembpc8ZEyPT23eTCWs7MUSNhWwD1VE2iS3dwbAHZ`
- `Bitcoin (BTC)`: `bc1peusah92c8dlsrkf7drmcjhm7e4u07nfuqgl76pw9r3a4skfnzu2qljhlat`
