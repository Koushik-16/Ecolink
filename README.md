# EcoLink

**Your Windows PC, Android phones and tablets as one: files, calls, messages, notifications, screens and
clipboard, directly over your own Wi-Fi. No account, no cloud, no tracking.**

EcoLink connects one Windows 11 PC with up to 14 Android devices. Each pair of devices is linked once by scanning a
QR code. After that they find each other and connect by themselves, with every byte encrypted between them,
with a post-quantum key exchange (ML-KEM). When there is no common Wi-Fi, calls, messages and small files go over Bluetooth.

<p>
  <img src="docs/images/devices.png" width="24%" alt="Connected devices">
  <img src="docs/images/panel.png" width="24%" alt="Control panel of a device">
  <img src="docs/images/dialer.png" width="24%" alt="Phone app">
  <img src="docs/images/touchpad.png" width="24%" alt="Touchpad and keyboard for the PC">
</p>

*The pictures come from the automatic screen tests and show invented names and numbers.*

> **Status: 0.2.2, an early version.** Much of it is tested, some of it only by automatic tests. See
> [what has been tested](docs/FEATURES.md#what-has-been-tested) and the [limitations](docs/LIMITATIONS.md).

## Download

| System | File | Needs |
| --- | --- | --- |
| Android | [`releases/EcoLink-0.2.2-android.apk`](releases/EcoLink-0.2.2-android.apk) | Android 15 or later, 64-bit ARM |
| Windows | [`releases/EcoLink-0.2.2-win-x64.exe`](releases/EcoLink-0.2.2-win-x64.exe) | Windows 11, x64 |

Compare the files with [`releases/SHA256SUMS.txt`](releases/SHA256SUMS.txt). How to install them, and which warnings
to expect: [releases/README.md](releases/README.md).

## Start

1. Install EcoLink on the PC and on the phone or tablet, both in the same Wi-Fi.
   No Wi-Fi around? Turn on the hotspot of any one device and join it with the others.
   Some devices on the Wi-Fi and some on a hotspot also works, if one device reaches both.
2. On one device choose **Add device**; it shows a QR code. Scan it with the other one.
3. Open a device in the app to see everything the two can do with each other.

Each ability is off until you allow it in Android's own question. Nothing else has to be set up.

## Features in short

- **Files:** send files, folders and photos both ways, resume after an interruption, browse and preview the other
  device's files, choose where they arrive, keep folders in step.
- **Calls:** see, answer, decline and start the phone's calls from the PC or tablet. On Android also a complete phone
  app with recent calls, favourites, search, speed dial, notes, reminders and blocking.
- **Messages and notifications:** read and send texts, see and answer notifications, control music.
- **Screens and cameras:** see another device's screen or camera, open single apps, control it from the PC.
- **Control the PC:** use the phone or tablet as touchpad, keyboard, slide remote and drawing pad, control music and
  volume, and start commands that you have set up.
- **Sound and headphones:** hear one device on another, and share one pair of Bluetooth headphones.
- **Clipboard, wake-up and more:** copy here and paste there, ring a lost phone, work without Wi-Fi over Bluetooth.

The complete list, with what works on which system: **[docs/FEATURES.md](docs/FEATURES.md)**

## Documents

| Document | Contents |
| --- | --- |
| [Features](docs/FEATURES.md) | Everything EcoLink does, and what has been tested |
| [Limitations](docs/LIMITATIONS.md) | What it cannot do, and why |
| [Specifications](docs/SPECIFICATIONS.md) | Requirements, protocol, ports, formats, limits, tech stack |
| [Data and privacy](PRIVACY.md) | Which data is used, where it stays, every permission |
| [Security](SECURITY.md) | How it is protected, security rules, how to report a problem |
| [Building](docs/BUILDING.md) | How to build and test both apps |

## What is in this repository

| Folder | Contents |
| --- | --- |
| [`android/`](android) | Android app: Kotlin, Jetpack Compose |
| [`windows/`](windows) | Windows app: WinUI 3, .NET 10 |
| [`core/`](core) | Shared Rust core of both apps: identity, pairing, encryption, transfers, reconnecting |
| [`docs/`](docs) | Documentation |
| [`releases/`](releases) | Finished apps with their checksums |

## Licence

[MIT](LICENSE). The typeface Manrope is under the [SIL Open Font License](android/licenses/Manrope-OFL.txt).
EcoLink is not connected with Google, Microsoft, Apple, Samsung or vivo.
