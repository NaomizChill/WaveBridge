# Changelog

All notable changes to WaveBridge are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and releases use [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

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
