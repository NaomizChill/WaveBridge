# WaveBridge

English | [Русский](README.ru.md)

WaveBridge streams Android phone system audio, album artwork, synchronized lyrics, and remote playback controls to Android TV over local Wi-Fi, Ethernet (TCP port `47820`), or Bluetooth RFCOMM.

[![Android 10+](https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84?logo=android&logoColor=white)](phone-sender/build.gradle.kts)
[![Release v1.0.0](https://img.shields.io/badge/Release-v1.0.0-1f6feb)](CHANGELOG.md)
[![Kotlin 2.2 · Compose](https://img.shields.io/badge/Kotlin-2.2%20%C2%B7%20Compose-7F52FF?logo=kotlin&logoColor=white)](gradle/libs.versions.toml)
[![License Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue)](LICENSE)

Status: initial `v1.0.0` release, actively maintained, verified on Pixel 9 Pro and RockTek RT-G2 Next (Android TV 14). WaveBridge streams audio and media metadata only; use Google Cast if you need screen or video casting. Release history is in [CHANGELOG.md](CHANGELOG.md).

## Why WaveBridge instead of Bluetooth Audio or Google Cast

| Capability | WaveBridge | Standard Bluetooth A2DP | Google Cast |
| --- | --- | --- | --- |
| Audio transport | LAN TCP Opus (`128`, `192`, `256 kbps`) or `1536 kbps` lossless 16-bit 48 kHz PCM, with BT fallback | Lossy Bluetooth codec recompression (many Android TVs lack an A2DP sink) | App-controlled stream handoff or full-screen mirror |
| Video lip-sync | `40 ms` jitter target (`10 ms` PCM frames) on LAN, `60 ms` (`20 ms` Opus) on Bluetooth | Higher A2DP buffering delay on standard receivers | App-managed Cast buffer delay |
| App coverage | Playback capture via `MediaProjection` (apps permitting capture) or privileged Shizuku `AudioPolicy` | System-wide audio | Requires Cast SDK support in each app |
| Lyrics and TV DSP | Embedded and LRCLIB synced lyrics (auto-fetch on by default), 2-stage biquad EQ presets, Loudness, 3:1 Night DRC | None | None |
| Network boundary | TV TCP server restricted to local subnets, TOFU prompt, and `HMAC-SHA256` pairing | Local radio link | Cast discovery and app-specific Cast receiver sessions |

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

### First-time device setup

Install `phone-sender-release.apk` on Android 10+ and `tv-receiver-release.apk` on Android TV 10+, then grant permissions as prompted in each app. On Android 13+ sideloaded phones, open App Info once and select `Allow restricted settings` before switching on `WaveBridge Remote Volume Keys` or Notification Access. To mute phone speakers while streaming, install and start Shizuku and approve WaveBridge from the `Silent Phone (Shizuku)` card.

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

## Audio pipeline

```mermaid
flowchart LR
    A["Phone Capture<br/>Shizuku AudioPolicy or MediaProjection<br/>48 kHz Stereo 16-bit PCM"] --> B["Encoder & DTX<br/>Opus 20 ms or Raw PCM<br/>-69 dBFS Silence DTX"]
    B -->|"LAN TCP :47820<br/>HMAC-SHA256"| C["TV JitterBuffer<br/>Music 160 ms / Video 40 ms<br/>Drift & Burst Control"]
    B -->|"Bluetooth RFCOMM<br/>Fallback & Handover"| C
    C --> D["PCM DSP & AudioTrack<br/>2-Stage Biquad EQ, Loudness, Night DRC<br/>TOSLINK 45 s Keep-Alive"]
```

On the phone, WaveBridge captures 48 kHz stereo 16-bit PCM either silently through Shizuku (`AudioPolicy` + `AudioMix`, muting local phone speakers) or through Android `MediaProjection` playback capture (keeping local speakers active). Frames pass through a `-69 dBFS` silence detector (`1.8 s` active silence holdover, `400 ms` call-pause holdover, `200 ms` DTX heartbeats) and encode into Opus (`128`, `192`, or `256 kbps`) or raw PCM (`1536 kbps` `20 ms` frames in Music Lossless mode over LAN, `10 ms` frames in Video mode over LAN).

If LAN TCP (`47820`, advertised over mDNS as `_wavebridge._tcp.`) is unavailable when connecting, `Auto (LAN first)` falls back to Bluetooth RFCOMM (`WaveBridgeAudio`) and upgrades to LAN TCP when the receiver returns a reachable LAN IP during handshake, swapping the active socket while keeping the audio session open. On the TV, an ordered adaptive jitter buffer absorbs Wi-Fi bursts and clock drift (`160 ms` target in Music mode, `40 ms` LAN or `60 ms` Bluetooth in Video mode), passes audio through the DSP stage (gain, 2-stage biquad EQ with `Original`, `Warm Bass`, `Voice` / `Clear Voice`, and `Night` presets, Loudness, 3:1 Night DRC, soft limiter, 12-band FFT spectrum), and writes to `AudioTrack` with optional `45 s` silent keep-alive for external TOSLINK AV receivers.

## Modules and features

The repository has three Gradle modules configured for Android SDK 36 (`minSdk = 29`, Java 17):

- `:shared` holds the `'WB' v1` binary framing codec, Challenge-Nonce `HMAC-SHA256` protocol helpers, `AdaptiveJitterBuffer`, `PcmDspPipeline`, `SpectrumAnalyzer`, `LrcParser`, `DeviceArbitrationStateMachine`, and cover palette and waveform math.
- `:phone-sender` runs the foreground capture service, Shizuku privileged pipe service (`ShizukuAudioUserService`), active `MediaSession` and `MediaStyle` notification fallback monitor, embedded metadata and LRCLIB lyrics repository (auto-fetch enabled by default), Quick Settings tile (`WaveBridgeTileService`), optional Auto-DND controller, and Material 3 UI (`MainActivity`).
- `:tv-receiver` runs the RFCOMM and LAN TCP server, Trust-on-First-Use pairing store, Opus/PCM decoder and `PcmOutputEngine`, persistent 50-track playback history (`TvHistoryStore`), D-pad player, lyrics, and Quick Settings drawer UI, and `#000000` OLED ambient clock.

Playback and control details:

- Lyrics priority reads embedded track metadata or notification extras first and falls back to LRCLIB automatically when `Auto-fetch LRCLIB` is enabled. TV playback has `-0.5 s`, `0.0 s`, and `+0.5 s` offset chips, pauses auto-scroll for `4.5 s` during manual D-pad browsing, and supports line clicks or D-pad center seeking.
- Playback history keeps up to `50` deduplicated entries on TV disk (`history.json` and `96 px` JPEG thumbnails in `thumbs/`) and includes a `Clear` button in the History overlay.
- Output volume supports `Stream Gain (Optical)` (`-48 dB` to `0 dB` software gain for fixed optical or HDMI outputs) and `TV System (CEC)` (`STREAM_MUSIC` hardware steps). Pressing `Return to phone` on the phone card, the phone return icon on the TV player toolbar, or `Audio to phone` inside Quick Settings stops TV playback and returns audio to the phone.
- Optional background volume keys rely on `WaveBridgeVolumeAccessibilityService`, which sets `android:canRetrieveWindowContent="false"`, subscribes to no UI events (`accessibilityEventTypes=""`), and intercepts `KEYCODE_VOLUME_UP`, `KEYCODE_VOLUME_DOWN`, and `KEYCODE_VOLUME_MUTE` only while streaming with background volume keys enabled, even when another foreground app such as YouTube or Spotify is visible.

## Security and device pairing

- The TV TCP server accepts connections only from local subnet IPv4/IPv6 addresses (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, link-local `169.254.0.0/16` / `fe80::/10`, loopback, IPv6 site-local `fec0::/10`, and IPv6 ULA `fc00::/7`).
- New LAN senders with no stored pairing credential trigger a 10-second TV D-pad prompt (`Allow & trust` / `Reject`); existing trusted owners stay intact unless replaced. Approved pairs store a 256-bit secret and verify later reconnects and BT-to-LAN handovers with single-use challenge-nonce `HMAC-SHA256`.
- Only one phone owns TV audio output at a time. A second connecting phone waits in `STANDBY_BUSY` until the owner confirms or declines a 10-second takeover prompt on TV (or auto-preempts if the active stream has been idle/silent for 15 seconds).

## License

WaveBridge is licensed under the [Apache License 2.0](LICENSE).

## Support

WaveBridge is free and open-source under the Apache 2.0 license, with all features available on GitHub and no paid tiers or subscriptions. If the app is useful to you, you can leave a one-time thank-you tip on [Boosty](https://boosty.to/naomizchill/donate) (accepts Russian and international cards). Tips are purely voluntary and come with no perks or obligations.
