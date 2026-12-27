# Building

Both apps contain the same Rust core. Install [rustup](https://rustup.rs) first.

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
`windows\scripts\release.ps1` makes the single `.exe`.

## Tests

| What | Command |
| --- | --- |
| Core | `cargo test` in `core/` (`--features store` for the database of the PC) |
| Android logic and screens | `./gradlew :app:testPlayDebugUnitTest` in `android/` |
| Pictures of the screens | `./gradlew :app:recordRoborazziPlayDebug`, then see `app/build/outputs/roborazzi` |
| Android on a device | `./gradlew :app:connectedPlayDebugAndroidTest` |

Without a second device, the test peer stands in for a PC. It prints a code for the app to scan:

    cd core
    cargo run -p ecolink-peer -- pair

## Changing the core

Both apps depend on it. Never change protocol field numbers, close codes, the `ecolink:` prefix, or the hash and
exporter labels without changing both apps. Then run the tests of the core and of both apps.
