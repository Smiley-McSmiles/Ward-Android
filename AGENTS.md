# Ward-Android Engineering Guardrails

## Architecture & Protocol Scope
- **Shared Matrix Engine (Option A)**: Matrix protocol and E2EE run through `Ward-Rust/crates/ward-matrix-jni` (`libward_matrix_jni.so` in `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}`). Keep `MatrixBridge.kt` `external fun` signatures in lockstep with `crates/ward-matrix-jni/src/lib.rs`.
- **Dual-Protocol Routing**: Route sessions through `AccountBackend` (`WardCore.sessions`), never assuming `xmppSession(...)` is non-null or picking `accounts.first()` without checking `account.isMatrix`.
- **Fail-Closed Encryption**: Never send plaintext messages or edits (`sendEdit()`) in an encrypted XMPP or Matrix chat. Unencrypted public Matrix rooms use plaintext; encrypted Matrix rooms are permanently fail-closed.
- **UI Separation**: Matrix `AccountSettingsPage`, `DevicesSheet`, `ServerTab`, and QR dialogs (`https://matrix.to/#/...` / `MatrixVerifySheet`) must hide XMPP-only UI (`OpenPGP`, `Ward PQ`, `OMEMO`, `xmpp:` URIs). Keep a single `Groups & Spaces` filter pill (no duplicate `Spaces` pill).
- **Schema Migrations**: Whenever Room entities change, bump `WardDatabase` version, commit the generated `app/schemas/.../<version>.json`, and extend `WardDatabaseMigrationTest`.
