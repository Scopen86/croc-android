# Croc Mobile (Android)

Native Android app for [croc](https://github.com/schollz/croc): send and
receive files with any other croc client, using the same codes, relays and
end-to-end PAKE encryption as the CLI.

> Final-project build for a network-programming course. Fork of
> `schollz/croc`; the Go core is unmodified except for the new `mobile/`
> binding package.

## Architecture

```
┌──────────────────────────── Android app ────────────────────────────┐
│ MainActivity (Jetpack Compose UI)                                   │
│      │ observes StateFlow                     ▲ intents            │
│      ▼                                        │                     │
│ TransferService ── owns the one Go session, foreground notification,│
│      │            multicast + wifi locks, wake lock                  │
│      │ gomobile (JSON config in, JSON events out)                    │
│      ▼                                                               │
│ mobile/crocmobile (Go) ──▶ src/croc Client.Send() / Receive()       │
└──────────────────────────────────────────────────────────────────────┘
        │                                    │
   LAN direct (sender's local relay,     public croc relay
   peer discovery, no internet needed)  (fallback, other networks)
```

- **Go core reused as-is** (`src/croc`). The new `mobile/` package is a thin
  gomobile-friendly wrapper: one transfer at a time, JSON config in, JSON
  events out (`code`, `progress`, `prompt`, `sas`, `done`, `error`).
  Terminal prompts are bridged to dialogs: `Options.Prompt` answers the
  accept/send/overwrite questions, `Options.VerifySAS` shows the two
  verification words.
- **Relay-only build** (`-tags croc_no_tailcat`): the optional
  Tailscale/Tailcat DERP data plane is compiled out. LAN-direct transfers
  still work — the sender's local relay + peer discovery are independent of
  Tailcat — and cross-network transfers use the normal croc relay. Like the
  CLI, the wrapper resolves the public relay pool (DNS TXT with fallback),
  probes it, and binds generated codes to the fastest relay, so CLI/web
  receivers probing pool candidates by code can find the phone off-LAN too.
  Send-side compression level is selectable in the app
  (off/fast/best → `Options.NoCompress`/`CompressLevel` in the Go
  core); flate levels are sender-chosen only and decode identically on any
  peer, so no protocol negotiation is needed.
- **Sender links open the app:** `https://getcroc.com/?code=…` (and
  `croc://receive?code=…`) deep links prefill the receive tab and code.
- **Custom relay:** an optional relay address (`host:port`), data-port list and
  relay password are validated in Kotlin (`RelaySettings`) and passed through
  `Config.Relay` / `RelayPorts` / `RelayPassword`. All toggles and relay
  settings persist in `SharedPreferences`.
- **Live speed & ETA:** `TransferMetrics` estimates throughput from Go progress
  events (sliding 5-second window); `formatSpeed` / `formatEta` render it in the
  transfer card. Received files can be opened, revealed in their folder, or
  deleted from the list.
- **Downloads output:** received files go to the public `Download/Croc` folder
  when "All files access" (`MANAGE_EXTERNAL_STORAGE`) is granted, otherwise to
  the app-specific `Crocs` folder. The receive row opens the file with
  `ACTION_VIEW` and the folder button opens DocumentsUI at `Download/Croc`.
- **Compression estimate:** `CompressionEstimator` samples 16 evenly spaced
  regions of the picked files, compresses the samples at the selected zlib
  level and extrapolates a rough on-the-wire size shown under the compression
  selector.
- **Force LAN:** sets the Go core's `OnlyLocal`. Because the core's receive-side
  discovery window is only ~200 ms, `LanPeerFinder` listens on croc's discovery
  multicast group first and passes the peer's local relay to the core as an
  explicit address.
- **Public relay directory:** Android's Go runtime cannot read the system DNS
  resolver, so the core would fall back to the legacy four-relay pool while
  croc web/CLI use `relays.getcroc.com`. `RelayDirectoryLoader` resolves the
  TXT directory (UDP to the system resolvers plus Cloudflare/Google DoH,
  cached for 60 s) and `PublicRelayDirectory` mirrors the Go hashing, so the
  transfer is pinned to the same relay the peer derives from the code.
- **Android specifics**
  - Picked files are `content://` URIs; the Go core needs real paths, so
    they are copied into the app cache first (deleted on removal/re-pick).
  - Received files go to the app-specific external dir `…/files/Crocs/`
    (no storage permission needed on modern Android); tap a file in the app
    to share/save it anywhere via the system share sheet.
  - `WifiManager.MulticastLock` + high-performance Wi-Fi lock so LAN
    discovery broadcasts arrive; a `dataSync` foreground service + partial
    wake lock keep long transfers alive with the screen off, and the screen
    is kept awake (`FLAG_KEEP_SCREEN_ON`) while the app is in the foreground.
  - Folder sending is **not** in this build (SAF tree handling); sending
    multiple files works.

## Build

Prerequisites: Go (version from `../go.mod`), JDK 21, Android SDK with
platform 35/build-tools 35 and an NDK (r28 used here), `gomobile`
(`go install golang.org/x/mobile/cmd/gomobile@latest`).

```powershell
# 1. Bind the Go core into android/app/libs/croc.aar (arm64 + x86_64)
./android/build-aar.ps1

# 2. Build the APK (the Gradle wrapper is committed)
./android/gradlew.bat -p android assembleDebug
# APK: android/app/build/outputs/apk/debug/app-debug.apk

# 3. Unit tests + lint (JVM, no device needed)
./android/gradlew.bat -p android testDebugUnitTest lintDebug
```

`local.properties` (sdk.dir) is machine-local and not committed; point it at
your SDK, or let Android Studio create it.

## Run & test

- **Phone (recommended for LAN-direct testing):** enable *Developer
  options → USB debugging*, connect USB, then
  `adb install -r android/app/build/outputs/apk/debug/app-debug.apk`.
  Put the phone and the desktop on the same Wi-Fi, send from either side,
  and watch for the direct (local) path in the logs.
- **Emulator:** the x86_64 ABI is included. Emulator networking is NATed, so
  LAN discovery will not work there — transfers use the relay path. That is
  expected, not a bug.
- **Desktop interop:**
  ```bash
  croc receive <code-from-phone>          # phone sends, desktop receives
  croc send <file>                        # desktop sends…
  # …then in the app: Receive tab → paste the code shown by the CLI
  ```

Debug the Go side with `adb logcat | grep -i croc` (croc logs at warn level
by default; enable *Debug* output by calling the core with debug config).
