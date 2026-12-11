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
  (off/fast/balanced/best → `Options.NoCompress`/`CompressLevel` in the Go
  core); flate levels are sender-chosen only and decode identically on any
  peer, so no protocol negotiation is needed.
- **Sender links open the app:** `https://getcroc.com/?code=…` (and
  `croc://receive?code=…`) deep links prefill the receive tab and code.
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
