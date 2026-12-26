# EcoLink

Links a Windows 11 PC, Android phones and tablets directly over the local network.
No account and no server: devices trust each other after scanning a QR code once.

| Folder | Contents |
| --- | --- |
| `app/` | Android app (Kotlin, Compose, Hilt). Flavors: `play`, and `pro` for direct installs |
| `rustcore/` | Gradle module that builds the Rust core and its Kotlin bindings |
| `core/ecolink-core/` | Shared Rust core: identity, pairing, encrypted QUIC sessions, reconnecting |
| `core/proto/` | Wire protocol |
| `core/peer/` | Test peer, stands in for a PC, phone or tablet during development |

## Build

Needs Android Studio, NDK 29.0.14206865, rustup with the `aarch64-linux-android` target, and
`cargo install cargo-ndk`. Open the folder in Android Studio and run `app`. Gradle builds the Rust part.
From a terminal, use JDK 21 or 25: `./gradlew :app:assemblePlayDebug`.

The Windows app builds this same core. It uses the `store` feature, an SQLCipher database, which needs `OPENSSL_SRC_PERL` to point to a native Windows Perl. Android does not use
it yet. After changing the core, run the tests of both apps, and never change protocol field numbers, close
codes, the `ecolink:` prefix or the hash and exporter labels without updating both.

Tests: `cargo test` in `core/` (add `--features store` for the database), `./gradlew :app:testPlayDebugUnitTest`, and with a device
connected `./gradlew :app:connectedPlayDebugAndroidTest`.

## Try pairing with the PC

    cd core
    cargo run -p ecolink-peer -- pair

Scan the code with the app. Phone and PC must be on the same network, and Windows Firewall must allow
`ecolink-peer` on it.

## Finding devices again

Paired devices are found with mDNS (`_ecolink._udp`) and signed broadcasts on UDP 47801, so a changed address
does not matter. Mobile devices call the PC on UDP 47800, or on another port if that one is taken.

## Wake-up calls

**Wake** on a device makes it ring, without any server:

- Connected: a message on the encrypted session.
- Android device asleep, or its app closed by the system: a Bluetooth LE advertisement, which Android delivers
  to the app even when it is not running. It is a keyed hash that only the called device recognizes and that
  expires after a few minutes. Both devices need Bluetooth on and must be within range.
- PC asleep: Wake-on-LAN. This depends on the PC's hardware and settings, above all over Wi-Fi.

It cannot reach a device that is switched off, or an app the user has force-stopped in the Android settings.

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
