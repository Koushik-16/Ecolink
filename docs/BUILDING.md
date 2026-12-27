# Building

[← Overview](../README.md) · [Specifications](SPECIFICATIONS.md) · **Building**

All apps contain the same Rust core. Install [rustup](https://rustup.rs) first.

## Android

Needs Android Studio, NDK 29.0.14206865, and:

    rustup target add aarch64-linux-android
    cargo install cargo-ndk

Open the folder **`android/`** (not the top folder) in Android Studio and run `app`. Gradle builds the core by itself.
In a terminal, with JDK 21 or 25:

    cd android
    ./gradlew :app:assemblePlayDebug

| Edition | For | Differs in |
| --- | --- | --- |
| `play` | Follows the rules of Google Play | No text messages, no remote control. Debug builds offer texts for testing |
| `pro` | Direct installation; this is the published APK | Everything |

For a release, create `android/keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`,
then run `./gradlew :app:assembleProRelease`. Git ignores this file. **Never publish the key**, and keep a copy of it:
without it, installed apps cannot be updated.

## Windows

Needs Windows 11 x64, the .NET SDK 10.0.400 or later, and Rust stable (MSVC) with the C++ tools of Visual Studio. In the top
folder:

    windows\scripts\setup.ps1
    dotnet build windows/EcoLink.Windows
    dotnet test windows/EcoLink.Tests

`setup.ps1` is needed once. It puts a portable Perl, checked by its checksum, and `uniffi-bindgen-cs` into `.tools`.
`windows\scripts\release.ps1` makes the single `.exe` for x64.

**For ARM64:** `release.ps1 -Platform ARM64` needs the ARM64 build tools of Visual Studio. Without them, build the core on Linux or in WSL and
hand it over:

    linux/scripts/setup.sh
    linux/scripts/windows-arm64-core.sh
    windows\scripts\release.ps1 -Platform ARM64 -Core <path to ecolink_core.dll>

## Linux

Needs a 64-bit Linux or WSL 2 with the .NET SDK 10, rustup, python3, make, Perl and a C compiler. In the top folder:

    linux/scripts/setup.sh
    dotnet build linux/EcoLink.Linux
    dotnet test linux/EcoLink.Linux.Tests
    linux/scripts/package.sh x64        # or arm64: makes the .deb and the .tar.gz in artifacts/

`setup.sh` is needed once. It puts Zig, checked by its checksum, and the other tools into `.tools`; nothing is installed for the whole system. Zig links the
core against an old glibc, so that the packages also run on older systems, and builds for ARM64 on any PC.

## Tests

| What | Command |
| --- | --- |
| Core | `cargo test` in `core/` (`--features store` for the database of the PC) |
| Windows, and what both PC apps share | `dotnet test windows/EcoLink.Tests` |
| Linux pages and services | `dotnet test linux/EcoLink.Linux.Tests` on a desktop, or with `xvfb-run` |
| Android logic and screens | `./gradlew :app:testPlayDebugUnitTest` in `android/` |
| Pictures of the screens | `./gradlew :app:recordRoborazziPlayDebug`, then see `app/build/outputs/roborazzi` |
| Android on a device | `./gradlew :app:connectedPlayDebugAndroidTest` |

Without a second device, the test peer stands in for a PC. It prints a code for the app to scan:

    cd core
    cargo run -p ecolink-peer -- pair

## Changing the core

All apps depend on it. Never change protocol field numbers, close codes, the `ecolink:` prefix, or the hash and
exporter labels without changing every app. Then run the tests of the core and of all apps.
