# EcoLink

Links a Windows 11 PC, Android phones and tablets directly over the local network.
No account and no server: devices trust each other after scanning a QR code once.

| Folder | Contents |
| --- | --- |
| `app/` | Android app (Kotlin, Compose, Hilt). Flavors: `play`, and `pro` for direct installs |
| `rustcore/` | Gradle module that builds the Rust core and its Kotlin bindings |
| `core/ecolink-core/` | Shared Rust core: identity, pairing, encrypted QUIC sessions, reconnecting |
| `core/proto/` | Wire protocol |
| `core/peer/` | PC test peer, stands in for the Windows app during development |

## Build

Needs Android Studio, NDK 29.0.14206865, rustup with the `aarch64-linux-android` target, and
`cargo install cargo-ndk`. Open the folder in Android Studio and run `app`. Gradle builds the Rust part.
From a terminal, use JDK 21 or 25: `./gradlew :app:assemblePlayDebug`.

Tests: `cargo test` in `core/`, and `./gradlew :app:testPlayDebugUnitTest`.

## Try pairing with the PC

    cd core
    cargo run -p ecolink-peer -- pair

Scan the code with the app. Phone and PC must be on the same network, and Windows Firewall must allow
`ecolink-peer` on it.

## How pairing works

1. The device showing the code puts its Ed25519 public key, its addresses and a random one-time secret
   in the QR code.
2. The scanning device connects with TLS 1.3 over QUIC and accepts only that public key.
3. It proves that it knows the secret with a keyed hash bound to this TLS connection.
4. Both store each other's public keys. Later sessions need only the keys.

A code works once, expires (2 minutes in the app) and is closed after 5 wrong attempts. Unpairing on one
side also removes the device on the other side.

This replaces the Google sign-in, Firestore registry and 6-digit code of the original design document.
Firebase is not used at all.
