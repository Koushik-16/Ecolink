<p align="center">
  <img src="docs/images/hero.svg" width="100%" alt="EcoLink: your PCs, phones and tablets as one. No account, no cloud, no tracking.">
</p>

<p align="center">
  <a href="#download"><b>Download</b></a> ·
  <a href="docs/INSTALL.md"><b>Install</b></a> ·
  <a href="docs/USER-GUIDE.md"><b>How to use</b></a> ·
  <a href="docs/FEATURES.md"><b>Features</b></a> ·
  <a href="PRIVACY.md"><b>Privacy</b></a> ·
  <a href="SECURITY.md"><b>Security</b></a>
</p>

EcoLink connects your **Windows and Linux PCs, Android phones and tablets** directly with each other, up to 15 devices.
Send files, take calls, answer messages, mirror screens, share the clipboard and control one device from another. You link
two devices once by scanning a QR code; after that they find each other by themselves. Everything is encrypted from device
to device, and nothing passes through a server.

<p align="center">
  <img src="docs/images/windows-devices.png" width="72%" alt="The Windows app: a map of the connected devices and what can be done with them">
  <img src="docs/images/android-devices.png" width="23%" alt="The Android app: connected devices">
</p>

## What you can do

| | |
| --- | --- |
| 📁 **Files** | Send files and whole folders in every direction. Interrupted transfers continue. Look through another device, and keep folders in step. |
| 📞 **Calls** | See who is calling, answer, decline and start calls of your phone from a PC or tablet, with contacts and recent calls. A small card keeps the running call in sight. |
| 💬 **Messages and notifications** | Read and write text messages, answer and dismiss notifications. |
| 🖥️ **Screens and cameras** | See and control the screen of a phone, open a single app. Use the camera of any device from afar, with photos and videos. |
| 🖱️ **Control the PC** | The phone becomes a touchpad, keyboard, slide remote and drawing pad, or starts commands that you have set up. |
| 🎧 **Sound** | Play the sound of one device on another, in high resolution over Wi-Fi. Use the PC as a Bluetooth speaker. Control music, move headphones between devices. |
| 📋 **Clipboard** | Copy on one device, paste on another. |
| 🔔 **Find and wake** | Let a lost device ring, even when it sleeps. |

The complete list, with what works on which system: **[Features](docs/FEATURES.md)**

## It finds a way

<p align="center"><img src="docs/images/ways.svg" width="100%" alt="Same Wi-Fi or hotspot; through another device; Bluetooth"></p>

EcoLink needs **no internet**. Any Wi-Fi or the hotspot of any one device is enough. It always uses the fastest way and
changes to a better one without interrupting your files or calls. When something is wrong, it says what, names possible
causes, and offers a button that fixes it.

## Download

**Version 0.4.0** · an early version, see [what has been tested](docs/FEATURES.md#what-has-been-tested)

| System | File | Needs |
| --- | --- | --- |
| **Android** | [EcoLink-0.4.0-android.apk](releases/EcoLink-0.4.0-android.apk) | Android 15 or later, 64-bit ARM |
| **Windows** | [EcoLink-0.4.0-win-x64.exe](releases/EcoLink-0.4.0-win-x64.exe) | Windows 11, Intel or AMD |
| **Windows on ARM** | [EcoLink-0.4.0-win-arm64.exe](releases/EcoLink-0.4.0-win-arm64.exe) | Windows 11 on ARM. *Built and checked, but not yet started on a real device* |
| **Linux** (Ubuntu, Debian, Mint …) | [EcoLink-0.4.0-linux-x64.deb](releases/EcoLink-0.4.0-linux-x64.deb) | Ubuntu 20.04, Debian 11 or later, Intel or AMD |
| **Linux** (others) | [EcoLink-0.4.0-linux-x64.tar.gz](releases/EcoLink-0.4.0-linux-x64.tar.gz) | glibc 2.31 or later, Intel or AMD |
| **Linux on ARM** | [.deb](releases/EcoLink-0.4.0-linux-arm64.deb) · [.tar.gz](releases/EcoLink-0.4.0-linux-arm64.tar.gz) | The same, 64-bit ARM. *Not yet started on a real device* |

Not sure which one? Nearly every PC needs the file with **x64**. The [installation guide](docs/INSTALL.md) shows each step and
the warnings you will see. Checksums: [SHA256SUMS.txt](releases/SHA256SUMS.txt)

## Start in three steps

<p align="center"><img src="docs/images/pairing.svg" width="100%" alt="1. Show the code. 2. Scan it. 3. Connected."></p>

1. Install EcoLink on two devices and connect both to the same Wi-Fi, or to the hotspot of one of them.
2. Choose **Pair a device** on the PC, or **Add device** on Android, and scan the code with the other one.
3. Open a device in the app to see everything the two can do with each other.

Each ability is off until you allow it in Android's own question. You can also turn whole features off on every device.
The rest is in **[How to use EcoLink](docs/USER-GUIDE.md)**.

## Private by design

<p align="center"><img src="docs/images/private.svg" width="100%" alt="Data goes only from one of your devices to another, encrypted from end to end"></p>

- **Nothing is collected.** There is no account, no server of ours, no advertising and no statistics. → [Data and privacy](PRIVACY.md)
- **Encrypted between your devices** with TLS 1.3 and a post-quantum key exchange (X25519 with ML-KEM-768). → [Security](SECURITY.md)
- **Open source**, so that everybody can check it. It has not been audited by independent experts yet.

## Documents

| Document | Contents |
| --- | --- |
| [Install](docs/INSTALL.md) | Android, Windows and Linux step by step, updating, removing |
| [How to use](docs/USER-GUIDE.md) | Every feature with pictures, and help when something does not work |
| [Features](docs/FEATURES.md) | What works on which system, and what has been tested |
| [Limitations](docs/LIMITATIONS.md) | What it cannot do, and why |
| [Data and privacy](PRIVACY.md) | Which data is used, where it stays, every permission |
| [Security](SECURITY.md) | How it is protected, security rules, how to report a problem |
| [Specifications](docs/SPECIFICATIONS.md) | Requirements, protocol, formats, limits, tech stack |
| [Building](docs/BUILDING.md) | How to build and test the apps |

## How it is made

<p align="center"><img src="docs/images/parts.svg" width="100%" alt="Three apps for Android, Windows and Linux with one shared core in Rust"></p>

| Folder | Contents |
| --- | --- |
| [`android/`](android) | Android app: Kotlin, Jetpack Compose |
| [`windows/`](windows) | Windows app: C#, WinUI 3, .NET 10, and the code that both PC apps share |
| [`linux/`](linux) | Linux app: C#, Avalonia, .NET 10 |
| [`core/`](core) | Shared Rust core: identity, pairing, encryption, transfers, reconnecting |
| [`docs/`](docs) | Documentation |
| [`releases/`](releases) | Finished apps with their checksums |

## Licence

[MIT](LICENSE). The typeface Manrope is under the [SIL Open Font License](android/licenses/Manrope-OFL.txt).
EcoLink is not connected with Google, Microsoft, Samsung or vivo. All pictures show invented names and numbers.
