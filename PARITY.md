# Parity with Ward (Ward-Rust)

Ward for Android is the native Android companion to [Ward-Rust](https://github.com/Smiley-McSmiles/Ward-Rust), sharing
the same simultaneous XMPP + Matrix architecture and the `ward-matrix` Rust engine. This file tracks the desktop
feature set across both protocols and what the Android front end does today.

## XMPP

| Ward-Rust feature | Ward-Android |
| --- | --- |
| Sign in, several accounts, custom host/port/TLS, invites | Yes |
| Self-signed certificate handling | Trust on first use, with the server fingerprint in the XML log |
| Roster, presence, subscriptions, blocking | Yes |
| Contacts, contact requests, rename, groups | Yes |
| Profile photos: PEP (XEP-0084) and vCard fallback (XEP-0153) | Yes, cached locally and shown in chats |
| One-to-one chats, carbons, MAM catch-up, history | Yes |
| Markdown, code blocks, quotes, lists, tables, links | Yes |
| Replies, reactions, edits, retractions, receipts, read markers | Yes |
| Typing notifications, drafts, mentions, `/me`, message search | Yes |
| Message layout, text scale, accent colours, light/dark | Yes |
| File/image upload (XEP-0363), previews | Yes, including aesgcm-encrypted files (XEP-0454) |
| Voice messages | Yes, recorded with the device microphone |
| Groups and channels, private/public presets, members, roles, moderation | Yes |
| Topics, nicknames, invites, bookmarks with autojoin, group search | Partial (search UI is address based) |
| Server administration (XEP-0050), every Prosody/ejabberd command, forms, CAPTCHA | Yes, tested against Prosody 13 |
| User counts, online/registered user lists, uptime, account invites | Yes |
| XML console, service discovery browser, debug log | Yes |
| Notifications, background connection, boot autostart | Yes, with a `remoteMessaging` foreground service |
| Stream management and resumption (XEP-0198) | Yes when the server supports it; reconnects reuse the connection so a dropped stream can resume |
| Block screenshots and the recent-apps preview | Optional, under Security |
| Preferences generated from a typed schema | Yes, grouped by General, Appearance, Chats, Calls, Attachments, Notifications, Encryption, Privacy, Security, Accounts, Storage and Advanced |
| OMEMO (XEP-0384 legacy), device fingerprints, trust, BTBV | Yes |
| OMEMO 2 / SCE (XEP-0384 v0.8) | Yes: one-to-one, Ed25519 device bundles, SCE payloads, encrypted replies/reactions/edits/retractions; legacy OMEMO 0.3 fallback for contacts with only legacy devices |
| Encrypted files (XEP-0454 aesgcm) | Yes |
| OpenPGP (XEP-0373/0374) | Basic XEP-0374 text, key generation, PEP key publication/fetch |
| Audio/video calls (Jingle, WebRTC, XEP-0353) | Yes: JMI propose/accept, Jingle session/ICE/DTLS, audio and video, mute/speaker/hangup; bundled Ward ringtone and dial tone with per-sound settings |
| OMEMO 2 group encryption | Not yet |
| Global search, chat export | Yes (SQLite FTS/LIKE search and Markdown chat export) |
| Link previews | Partial (Matrix `preview_url`; XMPP link previews not yet) |
| Tray icon, XDG desktop search, systemd/runit, custom CSS | Desktop-only, no Android equivalent |

## Matrix

| Ward-Rust feature | Ward-Android |
| --- | --- |
| Shared `ward-matrix` Rust engine | Yes, compiled via `ward-matrix-jni` (`libward_matrix_jni.so`) with SQLite crypto persistence |
| Simultaneous XMPP + Matrix accounts | Yes, unified `AccountBackend` and conversation list |
| Client-Server API (v1.1–v1.16) & Sliding Sync (MSC4186) / v2 sync | Yes (with SQL-level 60-message sliding window & Room v9 index) |
| Password & SSO login | Yes |
| OIDC / MAS login (MSC3861) | Yes, via Chrome Custom Tabs (`androidx.browser`) with durable token rotation & in-place re-auth |
| Olm & Megolm E2EE (`vodozemac`) | Yes, DMs and encrypted rooms |
| Cross-Signing (master, self-signing, user-signing) | Yes |
| SSSS Recovery Key & Key Backup | Yes, bootstrap, unlock, backup, and restore |
| SAS Emoji & QR device verification | Yes, interactive emoji comparison and QR scan/display |
| Spaces & "Groups & Spaces" navigation | Yes, Space hierarchy, child rooms, join/knock/leave |
| Replies, reactions, edits, redactions, receipts, typing | Yes |
| Threads | Yes |
| Polls (MSC3381) | Yes |
| Spoilers & rich HTML/Markdown formatting | Yes |
| Encrypted & unencrypted media (`m.room.encrypted` / AES-CTR) | Yes |
| Matrix VoIP v1 (`m.call.*`) | Yes, 1:1 audio/video calls over WebRTC |
| MatrixRTC / LiveKit SFU calls (MSC3401) | Yes, group audio/video calls |
| Push notifications | Yes, UnifiedPush distributor registration (`MatrixPushRegistrar`) + foreground service |
| Matrix Server Administration | Yes, homeserver administration tools |
| Link previews, global search, chat export | Yes (`preview_url`, global/per-chat search, Markdown chat export) |

## Notes

- **XMPP legacy OMEMO** interoperates with Conversations, Dino, Gajim, and Ward-Rust.
- **XMPP OMEMO 2** uses Dino's libomemo/libsignal fork, relocated to a private package and with a small session-state
  patch that preserves the Ed25519 identity bytes. It interoperates with `ward-omemo` (Ward-Rust) in both directions
  and can coexist with Smack's legacy OMEMO engine.
- **Matrix E2EE** runs the exact same Rust `ward-matrix` and `vodozemac` implementation as Ward-Rust, exposed to Kotlin
  over JNI (`ward-matrix-jni`) with SQLite persistence.
- Sending is blocked rather than silently downgraded when encryption is expected but unavailable.
- The XMPP admin console is deliberately generic: it lists every XEP-0050 command the server advertises and runs the
  server's form, matching Ward-Rust.
