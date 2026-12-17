# Croc Android

<p align="center">
  <a href="https://github.com/Scopen86/croc-android/releases/latest"><img src="https://img.shields.io/github/v/release/Scopen86/croc-android" alt="Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-yellow.svg" alt="License: MIT"></a>
</p>

Native Android client for [**croc**](https://github.com/schollz/croc) — send and receive files with any croc client (CLI, desktop, browser) using the same codes, relays, and end-to-end PAKE encryption.

On the same Wi-Fi, transfers go **directly between devices** with no internet traffic; on different networks they fall back to the public croc relay.

<p align="center">
  <img src="docs/mobile-send.png" alt="Croc Android sending a file" width="260" />
  <img src="docs/mobile-send-dark.png" alt="Croc Android dark mode" width="260" />
  <img src="docs/mobile-receive.png" alt="Croc Android receiving a file" width="260" />
</p>

## Features

- **Send files** — pick one or more files, share the generated code; the recipient accepts on their side
- **Receive files** — paste a code, or tap a sender's `https://getcroc.com/?code=…` link and the app opens with the code prefilled
- **LAN-direct + relay fallback** — sender-hosted local relay with peer discovery on the same network, public relay pool (probed & bound to the code, like the CLI) otherwise; optional “Force relay” toggle
- **Selectable compression** - Off / Fast (HuffmanOnly, croc's historical default) / Best (level 9) on the send screen; the level is sender-chosen only, since flate streams decode identically on any peer (verified against a pre-feature desktop binary)
- **Custom relay** — optional own croc relay (`host:port`, data ports, password) for both send and receive; options are validated and persisted across restarts
- **Force LAN** — restrict transfers to direct local-network connections (no internet relay); receive mode listens for the peer's LAN advertisement and connects straight to its local relay, and the send screen shows the `croc --ip <phone>:9009 <code>` command for peers that cannot see LAN broadcasts
- **Compression size estimate** — the send screen roughly estimates the on-the-wire size for the selected compression level by sampling 16 evenly spaced regions of the picked files
- **Live speed & ETA** — transfer card shows a sliding-window throughput estimate and time remaining alongside bytes and percentage
- **Encrypted by default** — PAKE end-to-end encryption, resumable transfers, optional two-word SAS verification (`Confirm`) on both peers
- **Material 3 UI** — bottom Send/Receive navigation, light & dark themes, code-display hero with copy & share-link actions, live progress card, and a received-files list where tapping opens a file and the folder button reveals it in Downloads
- **Background-safe** — foreground service with multicast/Wi-Fi/wake locks, progress + cancel notification; screen stays awake while the app is in front
- **Interoperable** — verified against desktop croc in both directions (LAN-direct and relay-only), byte-for-byte identical files

## Install

1. Download the latest APK from [**Releases**](https://github.com/Scopen86/croc-android/releases/latest)
   (`croc-android-<version>-debug.apk`, Android 8.0+, arm64-v8a / x86_64).
2. Open the downloaded APK on the phone and allow installation from your browser/files app when prompted.

> This is a sideload (debug) build for the final project — not a Play Store release, and it is not signed with a release key.

## Usage

**Phone → computer**

1. In the app: *Send → Pick files → Send*. Share the generated code (e.g. `giant-rules-centered`) or tap **Share link**.
2. On the computer, this version of croc receives with the code as its argument (global flags go first):

   ```bash
   croc --yes giant-rules-centered
   ```

**Computer → phone**

1. On the computer: `croc send file.txt`, then either tap its `getcroc.com/?code=…` link on the phone or paste the code in the app's *Receive* tab and tap **Receive**.
2. Accept the file prompt in the app. Received files are saved to `Download/Croc/` (grant "All files access" once when the app asks; without it they stay in the app folder) and the received list opens or reveals them.

Options in the app (saved between launches): *Ask before sending*, *Force relay (disable LAN direct, optionally point at a custom relay)*, *Force LAN (local only)*, *Compression*, *Overwrite/resume on receive*, and *SAS word verification*. Received files can be shared or deleted from the list.

## Build from source

See [`android/README.md`](android/README.md) for the full setup (Go, JDK 21, Android SDK/NDK, gomobile). In short:

```powershell
# Bind the Go core into android/app/libs/croc.aar (relay-only, arm64 + x86_64)
./android/build-aar.ps1

# Build the APK
./android/gradlew.bat -p android assembleDebug
# → android/app/build/outputs/apk/debug/app-debug.apk
```

## How it works

```
MainActivity (Compose) ──observes──▶ TransferService ──gomobile──▶ mobile/crocmobile (Go)
                                            │                              │
                                 foreground service + locks        src/croc Client.Send/Receive
```

The Go core is upstream croc, bound via `gomobile` as the new [`mobile/`](mobile) package (JSON config in, JSON events out; terminal prompts bridged to dialogs). It is built with `-tags croc_no_tailcat`, i.e. **without** the optional Tailscale/Tailcat DERP data plane — LAN-direct and croc-relay paths are unaffected. The Go module path therefore stays `github.com/schollz/croc/v11`; nothing in `src/` was modified for the mobile build except the additions under `mobile/` and `android/`.

The Kotlin side keeps pure helpers (`TransferMetrics`, `RelaySettings`) unit-tested with JUnit (`./android/gradlew.bat -p android testDebugUnitTest`). The custom-relay fields map onto the existing Go `Config.Relay`, `RelayPorts`, and `RelayPassword` options in `mobile/crocmobile.go`.

The public relay pool is resolved on the Kotlin side (`PublicRelayDirectory`, `RelayDirectoryLoader`): Android's Go runtime cannot read the system resolver, so the Go core would otherwise fall back to the frozen four-relay pool while croc web and the CLI hash codes against the current `relays.getcroc.com` directory. The app queries that TXT record (system DNS over UDP, plus Cloudflare/Google DoH), derives the relay for a code (or generates a code bound to a reachable relay when sending), and passes it to the Go core as an explicit relay.

## Limitations

- Sending multiple files works; sending whole folders is not implemented yet (SAF tree handling).
- Debug-signed sideload APK only.
- The emulator is not a useful test target here (virtual NAT breaks LAN discovery and needs a hypervisor driver); a physical phone on the same Wi-Fi exercises the real direct path.

## Credits

Fork of [**schollz/croc**](https://github.com/schollz/croc) by Zack Schl615 — all protocol, relay, and cryptography work is upstream's. This repository adds the Android app and the gomobile binding only. Released under the [MIT License](LICENSE).
