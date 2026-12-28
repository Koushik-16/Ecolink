# Specifications

[← Overview](../README.md) · [Features](FEATURES.md) · **Specifications** · [Building](BUILDING.md)

<img src="images/parts.svg" width="100%" alt="Three apps for Android, Windows and Linux with one shared core in Rust">

## Requirements

| | Android | Windows | Linux |
| --- | --- | --- | --- |
| System | Android 15 (API 35) or later; built for API 37 | Windows 11 | glibc 2.31 or later, X11 or Wayland |
| Processor | 64-bit ARM | x64 or ARM64 | x64 or ARM64 |
| Network | Any Wi-Fi generation or Ethernet | The same | The same |
| Bluetooth | Optional. 5.0 or later recommended | Optional | Not used |
| Files | APK | One .exe, nothing to install | .deb and .tar.gz |

Group: up to 15 devices, with any number of PCs. This is what is tested, not a hard limit.

## Connection

| | |
| --- | --- |
| Transport | QUIC over UDP, TLS 1.3, raw public keys (RFC 7250), ALPN `ecolink/1` |
| Key exchange | X25519MLKEM768 (0x11EC) only: X25519 with ML-KEM-768, FIPS 203. No fallback |
| Encryption | AES-256-GCM |
| Port | UDP 47800 to be called, or another one if it is taken; a free one for calls to others |
| Discovery | mDNS `_ecolink._udp`, and signed broadcasts on UDP 47801 every 3 seconds while a device is missing |
| Keep-alive | Every 4 seconds. Numbered messages every 3 seconds prove that both directions work; without an answer the session ends after 30 seconds |
| Reconnecting | After 1 second, then slower up to 60 seconds; at once when the network changes or the screen turns on |
| Ways through others | The same end-to-end encrypted QUIC session inside datagrams of the connections with the device in between; at most two devices, chosen by round-trip time |
| Bluetooth link | Bluetooth Classic RFCOMM, service `284f4860-a8c7-48df-ba4d-72bec4b412d7`, same QUIC sessions inside |
| Wake-up | Bluetooth LE advertisement (Android), Wake-on-LAN on UDP 9 (PC) |
| Messages | Protocol Buffers, protocol version 1 ([`ecolink.proto`](../core/proto/ecolink.proto)) |

## Cryptography

| | |
| --- | --- |
| Identity | Ed25519 for signing; X25519 and a shared random 256-bit secret for wake-up calls |
| Hashes and proofs | BLAKE3, keyed and with separate contexts |
| Pairing secret | 128 bits, one use, 2 minutes, 5 wrong attempts |
| Storage on Android | AES-256-GCM through the Android Keystore, SQLCipher |
| Storage on Windows | SQLCipher. Its key is protected by the TPM, or by DPAPI for the Windows account if there is no usable TPM |
| Storage on Linux | SQLCipher. Its key is in a file with the rights 0600 |

## Media

| | |
| --- | --- |
| Files | Every format, unchanged. Checked with BLAKE3, 3 at a time, resumed after an interruption |
| Unfinished files | Deleted after 14 days |
| Live pictures | H.265, AV1, H.264, VP9, VP8: the first one that the receiver can decode and the sender can encode in hardware |
| Live pictures on Linux | H.265 and H.264, decoded by FFmpeg |
| Live sound | Uncompressed PCM with 16 or 24 bit, 48 or 96 kHz. Over Bluetooth Opus with 128 kbit/s |
| Live camera of a PC | H.264, up to 1920 × 1080 |
| Live touch | At most 125 positions of the finger in a second; the last one always arrives |
| Shared clipboard | Text, formatted text, and pictures up to 12 megapixels and 10 MB |

## Built with

| Part | Technology |
| --- | --- |
| Core | Rust (edition 2024), Tokio 1, quinn 0.11, rustls 0.23 with ring, ml-kem 0.3, prost 0.14, mdns-sd 0.23, BLAKE3, ed25519-dalek 3, x25519-dalek 3 |
| Bindings | UniFFI 0.32.2: Kotlin through JNA 5.19.1, C# through uniffi-bindgen-cs |
| Android | Kotlin 2.4.21, Jetpack Compose (BOM 2026.12.00) with Material 3, Hilt 2.61, Coroutines 1.11, CameraX 1.7.0, Navigation 2.10.2, SQLCipher 4.22.0, ZXing 3.6.0 |
| Android build | Android Gradle Plugin 9.5.3, Gradle 9.6.0, NDK 29, cargo-ndk |
| Android tests | JUnit 4, Robolectric 4.18.1, Roborazzi 1.84.0 |
| Windows | .NET 10, WinUI 3 with Windows App SDK 2.7.2, CommunityToolkit.Mvvm 8.4.2, H.NotifyIcon 2.4.1, NAudio.Wasapi 2.2.1, QRCoder 1.10.0, SQLCipher 4.21.0 with OpenSSL 4.1.0 |
| Linux | .NET 10, Avalonia 12.2.2, Tmds.DBus 0.95.2, ZXing.Net 0.16.11, the same code for devices, files and messages as on Windows; FFmpeg, PulseAudio or PipeWire tools of the system |

## How a link is made

1. The device that shows the code puts its public key, its addresses and a one-time secret into it.
2. The other one connects and accepts only this public key.
3. It proves with a keyed hash, bound to this TLS connection, that it knows the secret.
4. Both store each other's public keys. Later connections need only these.

Removing a device on one side also removes it on the other.
