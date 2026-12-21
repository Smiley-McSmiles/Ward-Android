<h1 align="center">Ward for Android</h1>

<p align="center">
  <img src="docs/ward.svg" alt="Ward icon" width="128" height="128">
</p>

<p align="center">
  <a href="https://github.com/Smiley-McSmiles/Ward-Android/releases"><img src="https://img.shields.io/badge/version-1.2.0-blue.svg?style=flat-square" alt="Version 1.2.0"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT%20%2F%20GPL--3.0-green.svg?style=flat-square" alt="MIT source, GPL-3.0 APK"></a>
  <img src="https://img.shields.io/badge/Kotlin-2.0-7F52FF.svg?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.0">
  <img src="https://img.shields.io/badge/Rust-ward--matrix--jni-DEA584.svg?style=flat-square&logo=rust&logoColor=white" alt="Rust ward-matrix-jni">
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4.svg?style=flat-square&logo=android&logoColor=white" alt="Jetpack Compose and Material 3">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg?style=flat-square&logo=android&logoColor=white" alt="Android 8.0 and newer">
  <a href="https://xmpp.org"><img src="https://img.shields.io/badge/protocols-XMPP%20%7C%20Matrix-purple.svg?style=flat-square" alt="XMPP and Matrix"></a>
  <a href="https://github.com/Smiley-McSmiles/Ward-Rust"><img src="https://img.shields.io/badge/calls-Jingle%20%7C%20MatrixRTC%20%7C%20WebRTC-orange.svg?style=flat-square" alt="Calls: Jingle, MatrixRTC, and WebRTC"></a>
</p>

<p align="center"><strong>Private messaging on the open XMPP and Matrix networks, in your pocket.</strong></p>

Ward for Android is the native Android companion for [Ward](https://github.com/Smiley-McSmiles/Ward-Rust). It supports
**simultaneous XMPP and Matrix accounts** in one unified interface, speaks the same protocols, uses the same encryption
models, and follows the same visual language as the desktop application so the desktop and the phone feel like one
product.

It is a complete Android messenger rather than a thin web wrapper: Kotlin and Jetpack Compose on the screen, Smack
and a native OMEMO stack for XMPP, the shared Rust `ward-matrix-jni` engine (`ward-matrix` + `vodozemac`) for Matrix,
Room and SQLite for local history and E2EE state, and a foreground service (plus UnifiedPush for Matrix) that keeps your
accounts connected and your messages arriving. It works with any XMPP or Matrix homeserver, including your own, and
interoperates with Conversations, Monal, Dino, Gajim, Element, and Ward for Desktop.

## Features

### Unified XMPP & Matrix
- **Simultaneous multi-protocol accounts.** Run XMPP and Matrix accounts side by side in one unified conversation list,
  with **Groups & Spaces** navigation, pinned and archived chats, message requests, and per-account profiles and avatars.
- **Your conversations, wherever you are.** One-to-one and group chats, replies, reactions, edits, delete for everyone /
  redactions, delivery and read receipts, typing notifications, drafts, mentions, `/me`, chat export, and full-text
  message search (in-chat and global), backed by a SQL-level sliding window for smooth scrolling in large rooms.
- **Markdown & rich formatting.** Bold and italic text, strikethrough, inline code, fenced code blocks, quotes,
  lists, tables, spoilers, link previews, and links are rendered natively without showing raw markup.
- **Files, images and voice.** Encrypted and unencrypted file/image uploads with previews, streaming local decryption
  (supporting 100+ MB `aesgcm://` attachments without OOM), and voice messages recorded on the device.
- **Audio and video calls.** One-to-one XMPP calls (Jingle Message Initiation, Jingle session negotiation, ICE/DTLS-SRTP
  through WebRTC) as well as **Matrix VoIP v1** (`m.call.*`) and **MatrixRTC / LiveKit** group calls, with STUN/TURN
  support, mute, speaker, and camera controls.
- **A good Android citizen.** A `remoteMessaging` foreground connection service with XEP-0198 stream management for
  XMPP, **UnifiedPush** support for Matrix, notifications with chat deep links, boot autostart, share and open intents,
  adaptive Material 3 with light, dark and accent colours, and optional screenshot / recent-apps preview blocking under
  Security.

### XMPP
- **Encrypted by default.** OMEMO 2 (XEP-0384 0.8 with Stanza Content Encryption) for one-to-one chats, with legacy
  OMEMO 0.3 available for contacts that only publish old devices, plus basic OpenPGP (XEP-0374). Per-device
  fingerprints, trust and distrust, blind trust before verification, a lock and trust state on every message, and
  automatic fallback only where it is safe.
- **Groups and channels.** Private groups and public channels with sensible presets, invites, a members panel, roles
  and moderation, topics, bookmarks with autojoin, and group search.
- **Server administration & tools.** Every ad-hoc command (XEP-0050) a server advertises, including Prosody and
  ejabberd module and configuration commands, a live XML console with raw stanza sending, a service discovery browser,
  and a debug log.

### Matrix
- **Shared Rust engine (`ward-matrix-jni`).** Powered by the same pure-Rust `ward-matrix` crate used in
  [Ward-Rust](https://github.com/Smiley-McSmiles/Ward-Rust), compiled natively via JNI with SQLite-backed E2EE state.
- **Olm & Megolm E2EE (`vodozemac`).** End-to-end encrypted DMs and rooms, **Cross-Signing** (master/self-signing/user-signing
  keys), **SSSS Recovery Key & Key Backup** (Megolm room key backup and restore), and interactive **SAS Emoji & QR
  device verification**.
- **Modern authentication.** Password login, SSO, and **OIDC / MAS (Matrix Authentication Service)** login via Chrome
  Custom Tabs (`androidx.browser`) with durable rotating refresh-token persistence and in-place re-authentication that
  preserves your local E2EE store and chat history.
- **Spaces, Threads, Polls, Pins & Spoilers.** Full **Spaces** hierarchy in **Groups & Spaces**, message threads,
  interactive polls, pinned messages, location sharing, stickers, power-level management, and inline spoilers.
- **Matrix Server Administration.** Built-in Matrix homeserver administration tools alongside XMPP XEP-0050 server
  management.

## Encryption

### XMPP (OMEMO 2, Legacy OMEMO, OpenPGP)
Ward for Android keeps legacy OMEMO and OMEMO 2 on the same account identity and device ID. That matters: other
clients cache one identity per device, so using a second, unrelated OMEMO 2 identity makes messages appear as
`PublicDataInconsistency` or `SenderNotFound`.

- **OMEMO 2** uses Dino's libomemo/libsignal fork, relocated into a private package, with the Ed25519 identity and
  Stanza Content Encryption used by current OMEMO clients.
- **Legacy OMEMO 0.3** uses Smack's OMEMO implementation. It remains available for older clients and can be selected
  per contact.
- **Per-chat choice.** Each contact can use `Default`, `OMEMO 2`, `Legacy OMEMO`, `Off` or, when enabled, `OpenPGP`.
- **No silent plaintext.** If encryption is expected and cannot be completed, Ward reports the problem instead of
  sending the message unencrypted.
- **Key management.** Device fingerprints can be reviewed or forgotten, and **Settings → Encryption → Repair OMEMO 2**
  rebuilds the local OMEMO 2 state from the legacy identity and republishes the bundle.

OpenPGP support is intentionally basic: text messages with XEP-0374, key generation, PEP publication and fetching.

### Matrix (Olm / Megolm via `vodozemac`)
Matrix E2EE is handled natively in Rust by `ward-matrix` and `vodozemac` (Apache-2.0), persisted in a per-account
SQLite crypto store via `ward-matrix-jni`:

- **Olm & Megolm** session management and automatic room key sharing for verified and trusted devices.
- **Cross-Signing & SSSS** for bootstrapping, importing, or verifying your account identity with a Recovery Key and
  restoring historical room keys from server-side Key Backup.
- **Interactive verification** using SAS Emoji comparison or QR code scanning/display.

## Install

The app requires **Android 8.0 (API 26) or newer**. Download the latest signed APK from the
[releases page](https://github.com/Smiley-McSmiles/Ward-Android/releases), then open it on the device and allow
installation from that source if Android asks. Ward is also being prepared for the main F-Droid repository; the
store metadata is in [`fastlane/`](fastlane/) and the fdroiddata build recipe is in [`fdroid/`](fdroid/).

There is no Play Store build. The APK is signed with a local development key; verify the SHA-256 published with each
release if you need to.

## Building from source

Requirements:

- JDK 17 or 21
- Android SDK 35 with build-tools 35.0.0
- Android NDK `27.2.12479018` (for rebuilding `libward_matrix_jni.so`)
- Rust toolchain with `cargo-ndk` and Android targets (`aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`)
- Gradle 8.9 (the wrapper downloads it)

### 1. Rebuild `libward_matrix_jni.so` (optional — prebuilt `.so` files are checked into `app/src/main/jniLibs/`)

From a sibling checkout of [Ward-Rust](https://github.com/Smiley-McSmiles/Ward-Rust), install the Rust Android targets
and `cargo-ndk`, then build the JNI libraries directly into `ward-android/app/src/main/jniLibs/`:

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk

export ANDROID_NDK_HOME=$HOME/Android/Sdk/ndk/27.2.12479018

cd /path/to/Ward-Rust/crates/ward-matrix-jni
cargo ndk \
  -t arm64-v8a \
  -t armeabi-v7a \
  -t x86_64 \
  -o /path/to/ward-android/app/src/main/jniLibs \
  build --release
```

### 2. Build the Android APK

```sh
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. `./build-apk.sh` is a small wrapper around the
same command. `./sign-release.sh` builds a release APK and signs it with the local Android debug key so it can be
installed directly; use your own signing configuration for a store build.

The `:omemo2` module builds Dino's GPL-licensed libomemo/libsignal fork from its tagged JitPack source and relocates it
into `org.ward.omemo2.signal` at build time. That keeps it from clashing with Smack's legacy OMEMO classes and means no
prebuilt encryption JARs are stored in this repository. Gradle needs network access to Google Maven, Maven Central and
JitPack for the first build.

For F-Droid, build the same unsigned release APK:

```sh
./gradlew --no-daemon :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release-unsigned.apk`.

### Trying it with a local Prosody

From the [Ward-Rust](https://github.com/Smiley-McSmiles/Ward-Rust) checkout, run:

```sh
tools/run-prosody
```

It prints a port and test users (`alice`, `bob`, `admin`, password `password`). In the Android emulator use
`10.0.2.2` and that port with the address `alice@localhost`. On a phone on the same network use the host's LAN
address and make Prosody listen on it.

## Architecture

```text
app/src/main/
  jniLibs/       prebuilt libward_matrix_jni.so (arm64-v8a, armeabi-v7a, x86_64)
  java/org/ward/android/
    data/          Room entities, DAO, typed preference schema and storage
    matrix/        MatrixBridge (JNI), MatrixSession, MatrixAuth (OIDC/MAS), MatrixCallManager, UnifiedPush
    protocol/      Unified AccountBackend abstraction across XMPP and Matrix
    xmpp/          Smack session, OMEMO, XEP-0050 admin, forms, extensions
    service/       foreground connection service and notifications
    ui/            Compose screens: chats, contacts, Spaces, admin, settings, dialogs
    util/          JIDs, colours, time formatting, Keystore-backed secrets
```

`WardCore` coordinates both `XmppSession` (Smack, roster, MUCs, OMEMO) and `MatrixSession` (`MatrixBridge` over JNI to
`ward-matrix-jni`) behind a unified `AccountBackend` interface. Room is the source of truth for the interface, so the UI
is reactive and survives Android killing and recreating activities. The foreground service keeps XMPP and Matrix
sessions alive and turns incoming messages into notifications, complemented by UnifiedPush for Matrix.

`PARITY.md` tracks the [Ward-Rust](https://github.com/Smiley-McSmiles/Ward-Rust) desktop feature set against the Android
implementation.

## Status

Ward for Android is usable for everyday one-to-one and group messaging across both XMPP and Matrix, including encrypted
conversations, Spaces, and audio/video calls. The following pieces are still being finished:

- OMEMO 2 group encryption (XMPP)
- Background ringing for incoming calls
- OpenPGP beyond the basic XEP-0374 text flow

The app never silently downgrades an encrypted chat to plaintext. See `PARITY.md` for the complete matrix and
`THIRD_PARTY_NOTICES.md` for the libraries included in the APK.

## Contributing

Bug reports, interoperability reports and pull requests are welcome at
[Smiley-McSmiles/Ward-Android](https://github.com/Smiley-McSmiles/Ward-Android). When reporting an encryption problem,
include the app version, the protocol (XMPP or Matrix), the other client and its version, the XML console or debug log
output around the failure, and whether XMPP chats used OMEMO 2 or legacy OMEMO. Do not paste private keys, recovery
keys, or account passwords.

## License

Ward for Android's own source is MIT-licensed, like [Ward-Rust](https://github.com/Smiley-McSmiles/Ward-Rust); see
[LICENSE](LICENSE) and [LICENSES/MIT.txt](LICENSES/MIT.txt). The Ward icon is Ward's icon.

The distributed APK links GPL-3.0-only encryption libraries — Dino's libomemo/libsignal fork, signal-protocol-java via
Smack, and Dino's curve25519 fork — so **the APK as a whole is distributed under GPL-3.0-only**. The full GPL text is
in [LICENSES/GPL-3.0-only.txt](LICENSES/GPL-3.0-only.txt). The bundled `ward-matrix-jni` / `vodozemac` Matrix stack is
MIT / Apache-2.0, and the bundled freedesktop.org call sounds are GPL-2.0-or-later. See
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for every component, its license and its upstream source, and
[LICENSES/](LICENSES/) for the license texts.
