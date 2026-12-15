# Changelog

All notable changes to WaveBridge are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and releases use [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.1.0] - 2026-12-15

### Added

- Add a 5-band custom equalizer (`60 Hz` low shelf, `230 Hz`, `910 Hz`, and `3.6 kHz` peaking, `10 kHz` high shelf; `±12 dB` in `0.5 dB` steps) in `:shared` `PcmDspPipeline` that updates biquad coefficients live without resetting filter delay lines and scales auto-headroom up to `15 dB` for active boosts.
- Add a `Custom` EQ preset chip, expandable 5-slider panel with `Reset (0 dB)`, and `70 ms` sync debounce on the phone, paired with a `Custom` selector in the TV Quick Settings drawer.
- Add `Mono` fold-down, `L-R Balance` (`-100%` to `+100%` in `25%` steps on TV, `5%` steps on phone), and noise-gated `Auto-Leveler` in `:shared` `PcmDspPipeline`, synced between phone and TV.
- Persist per-TV audio and sync settings on the phone in `SharedPreferences` JSON keyed by receiver Bluetooth MAC, LAN host/port, or name, restoring EQ preset, custom bands, latency profile, volume mode, Video A/V offset, `Mono`, `L-R Balance`, `Auto-Leveler`, Night DRC, and Loudness when reconnecting to each TV.
- Add Wi-Fi / LAN QR quick-connect (`wavebridge://connect?host=<ip>&port=47820&name=<tvName>` via ZXing Core with strict host/port validation, zero Google Play Services or MLKit): compact QR card + centered D-pad modal on TV `IdleReadyScreen`, manifest deep link handler and `Camera2` + manual scanner dialog on phone, plus a separate D-pad support/donation QR modal (`TvDonationDialog`) with proportioned focus sizing.
- Add a `1×1` Android home screen toggle widget (`WaveBridgeWidgetProvider` with `@android:id/background`, `clipToOutline`, Android 12+ `system_app_widget_background_radius`, and `20dp` pre-API 31 backgrounds) and per-TV pinned shortcuts (`ShortcutManagerCompat`) targeting `StartCaptureTrampolineActivity`.
- Add in-app GitHub Releases OTA update checking, APK download, and installation (`PhoneOtaManager`, `TvOtaManager`, `GitHubOtaClient`): checks `releases/latest` (or `releases?per_page=10` when pre-release opt-in is enabled) automatically at most once per 24 hours or on demand, restricts downloads to HTTPS URLs on allowlisted GitHub hosts into private `cacheDir/updates/`, verifies package name, strictly higher `versionCode`, and matching SHA-256 signing certificate digest, streams silent installs via `pm install -r -S` through Shizuku on phone with `FileProvider` fallback, and provides a proportioned D-pad update dialog (`TvOtaDialog`) on TV.
- Add a `Choose another` LRCLIB candidate picker (`/api/search`) in the phone Now Playing card, `WaveBridge/1.1.0` `User-Agent` headers, and capped `Retry-After` handling on HTTP `429` and `503` responses.
- Add phone controls to toggle the TV OLED ambient clock, set or clear the TV sleep timer (`Off`, `15`, `30`, `60 min`) with live remaining countdown, and adjust Video A/V sync target buffer offset (`-20` to `+160 ms`, clamped to a `20 ms` minimum floor) synced into `AdaptiveJitterBuffer` and `lyricsAudioDelayMs`.
- Add a persistent TV lyrics font size toggle (`Compact`, `Normal`, `Large`) and confirmation-gated `Reset TV pairing` / `Forget trusted phones` actions on phone and TV.
- Add 9 translations (`de`, `ja`, `fr`, `ko`, `zh-rTW`, `it`, `pt`, `pt-rBR`, `pl`) alongside `en`, `ru`, `es`, and `zh-rCN` (13 locales total) with Android 13+ Per-App Language support (`generateLocaleConfig` and `localeFilters`).
- Add a two-column adaptive layout on phone widths `>= 640 dp`, animated TV screen and overlay transitions with preserved D-pad focus, and a support dialog on the phone with Boosty and voluntary crypto wallet addresses (`USDT (TON)`, `USDT (TRC-20)`, `USDT / USDC / ETH (EVM)`).
- Add one-tap batch permission setup through Shizuku (`ShizukuPermissionGranter`) for `com.ilya.tvstream.sender`: grants `RECORD_AUDIO`, `BLUETOOTH_CONNECT`, and `POST_NOTIFICATIONS`, unlocks Android 13+ `ACCESS_RESTRICTED_SETTINGS`, enables `WaveBridgeNotificationListener`, whitelists battery optimization, and attempts to append `WaveBridgeVolumeAccessibilityService` without overwriting existing accessibility services, reporting per-item results and flagging firmware-blocked Accessibility writes.
- Replace blind startup permission prompts on TV with a D-pad `TV Permissions` checklist (`TvPermissionsDialog`) explaining Wi-Fi/LAN (no permissions required), optional Bluetooth discovery/connect, Android 13+ notifications, and unknown-app install access, with `Grant all needed` and `Wi-Fi only (skip)` actions.
- Add per-app audio capture filtering on phone (`All media`, `Selected only`, `Exclude apps`) backed by launcher `<queries>` discovery (no `QUERY_ALL_PACKAGES`), search/player prioritization in `AudioAppFilterDialog`, and separate UID rules in both `MediaProjection` (`AudioPlaybackCaptureConfiguration`) and Shizuku `AudioMixingRule`.
- Add `dependenciesInfo { includeInApk = false; includeInBundle = false }` in `:phone-sender` and `:tv-receiver`, Fastlane metadata (`en-US`, `ru-RU`), and Obtainium/IzzyOnDroid catalog setup notes in the README.
- Add `sourcePlatform` identification in `HelloPayload` (`:shared` `SourcePlatform` / `SourcePlatformKind` for `ANDROID`, `WINDOWS`, `STEAMOS`, `LINUX`, `MACOS`, and `UNKNOWN` fallback while remaining backward-compatible with `v1.0.0` clients): `PhoneTransportManager` sends `ANDROID` on initial and handover `HELLO` frames, and `:tv-receiver` (`TvSourceDeviceUi`) shows source-specific icons, fallback device and stream titles, OLED ambient labels, `MediaSession` fallback titles, foreground notifications, empty lyrics hints, and return-audio actions for phone and [WaveBridge Desktop](https://github.com/NaomizChill/WaveBridge-Desktop) senders.

### Changed

- Keep `'WB' v1` wire compatibility with `v1.0.0` receivers and senders by transmitting custom EQ, `Mono`, `L-R Balance`, `Auto-Leveler`, Video A/V offset, and remote TV sleep/OLED state only through optional defaulted fields in `ProfileUpdatePayload` and `HeartbeatPayload` while leaving existing `@Serializable` enums unchanged.
- Rename visible transport labels from `LAN TCP` / `LAN Only` / `LAN Endpoint` to `Wi-Fi / LAN` across all 13 locales while preserving `'WB' v1` wire identifiers.
- Enable predictive back (`android:enableOnBackInvokedCallback="true"`) in both manifests and `windowSoftInputMode="adjustResize"` on phone, and preserve open sheet, dialog, and lyrics state across configuration changes with `rememberSaveable`.
- Move OTA `cacheDir/updates/` stale-APK cleanup off the main thread in `TvOtaManager` and `PhoneOtaManager`, and await `initCleanupJob.cancelAndJoin()` before downloading so initial cleanup cannot race with a new update download.
- Move Perfetto-profiled gradient shader construction and animated color/tint reads in `TvPlayerScreen` and `TvThemeExtractor` to the draw phase and downsample cover art before `Palette` extraction (`467` TV frames measured at `14.52 ms` avg and `0` frames over `33 ms`, down from `26.62 ms` avg and `77` frames over `33 ms`).
- Refine `TvPlayerScreen` lyrics `verticalFadingEdge` (`BlendMode.DstIn` inside `drawWithCache`) into split multi-stop `34.dp` top and `50.dp` bottom alpha masks with matching `34.dp` / `52.dp` `LazyColumn` padding so top and bottom edges blend smoothly into cover gradients without abrupt cutoff.
- Stack the `IdleReadyScreen` header action row beneath the title block inside a wider (`0.88f`) card, allowing up to 2 headline lines and single-line action buttons (with ellipsis on the OTA button) so localized labels across all 13 languages fit cleanly without overlapping or clipping.

### Fixed

- Fix Shizuku loopback connect leaks and brief loud phone-speaker spikes during connect, disconnect, and app force-stop: wait for `AudioRecord.startRecording()` and the initial `150 ms` read check inside `StreamMusicMuteGuard` (`ShizukuAudioUserService`), unregister `AudioPolicy` before stopping and releasing `AudioRecord`, enforce caller UID checks and `DeathRecipient` token cleanup, guard `register_audio_policy` (when replacing a prior policy) and `unregister_audio_policy` via shell `MasterMute` or transient `AudioFocus` plus temporary 0-volume fallback (`restoreIfStranded`), and run stranded-mute recovery safety nets in `SenderForegroundService`.
- Fix `TvReceiverCoordinator` jumping straight into the OLED ambient clock when a phone connects after the TV has been idle for more than 2 minutes: reset `lastUserInputElapsedMs`, telemetry emit timestamps, and non-manual ambient state on fresh connections while keeping ambient state intact across active Bluetooth <-> LAN handovers.
- Center `TakeoverBanner` as a scrim-backed D-pad modal (`340..460 dp`) with single-line actions (`Switch` / `Keep current` or `Allow & trust` / `Reject`) instead of a top-corner overlay strip.
- Fix near-black compression artifacts tinting `TvPlayerScreen` cover backdrops by ignoring low-saturation shadow pixels (`hsvSaturation >= 0.20f`, `MIN_CONTRASTING_CHROMA = 0.075f`) and grouping split contrasting hue clusters (`±25°`) in `TvThemeExtractor` and `CoverAccentMath` for consistent dual-tone cover backdrops.
- Fix Music mode (`~160 ms`) Wi-Fi / LAN stuttering during screen-off playback: hold `WifiLock` (`WIFI_MODE_FULL_HIGH_PERF`) on phone and TV during active LAN Music sessions instead of releasing it in `MUSIC`, extend the `AdaptiveJitterBuffer` crystal-drift detection window (`24 s`, `2.4 s` cooldown, higher burst threshold), raise the Music ceiling to `380 ms` with `75 s` decay, use `40 ms` fast-resume after short starvation, and reduce per-frame decode and framing allocations in `FrameCodec`, `AudioFramePacket`, `OpusDecoderEngine`, and `PcmOutputEngine` using reusable scratch buffers.
- Restore the space before the bullet in TV sleep clock badges (`23:57 • Sleep 29:41`).

## [1.0.0] - 2026-12-07

### Added

- Add `phone-sender`, `tv-receiver`, and `shared` modules supporting Android 10+ (API 29+).
- Stream phone audio, artwork, synced lyrics, and remote playback controls over LAN TCP (port `47820`, mDNS `_wavebridge._tcp.`) and Bluetooth RFCOMM (`WaveBridgeAudio`), upgrading from Bluetooth to LAN when the receiver returns a reachable LAN IP during handshake.
- Support Music mode (`160 ms` target jitter buffer, Opus `128`/`192`/`256 kbps`, or `1536 kbps` 16-bit 48 kHz lossless PCM over LAN) and Video lip-sync mode (`40 ms` jitter target with `10 ms` PCM on LAN, or `60 ms` with Opus on Bluetooth).
- Add adaptive jitter buffering with burst expansion, clock-skew trim/stretch compensation, duplicate handover sequence suppression, and `-69 dBFS` silence DTX gating (`1.8 s` active silence holdover, `400 ms` call-pause holdover, `200 ms` heartbeats).
- Support silent loopback audio capture via Shizuku `AudioPolicy`, standard Android `MediaProjection` playback capture fallback, and an Android Quick Settings tile.
- Add TV 48 kHz PCM DSP with 2-stage biquad EQ presets (`Original`, `Warm Bass`, `Voice` / `Clear Voice`, `Night`), Loudness contour, 3:1 Night DRC, soft clipping limiter, 12-band FFT spectrum visualizer, and `45 s` TOSLINK keep-alive silence.
- Fetch synced and plain lyrics from embedded track/notification metadata first and fall back to LRCLIB automatically by default, with `-0.5 s` / `+0.5 s` offset adjustment and line-seek support.
- Add Now Playing metadata and artwork caching, cover-derived dark themes, bidirectional `Stream (dB)` and `TV System` volume sync, and a persistent 50-track TV playback history with `96 px` JPEG thumbnails and a clear button.
- Secure LAN connections with 10-second Trust-on-First-Use (TOFU) TV confirmation and single-use challenge-nonce `HMAC-SHA256`, plus active-device takeover prompts, `#000000` OLED ambient clock mode, background hardware volume key forwarding via AccessibilityService, and optional Auto-DND while streaming.
- Configure external release signing (`keystore.properties` and CI environment secrets) and GitHub Actions workflows for unit tests, Android Lint, debug builds, and tagged APK releases.
