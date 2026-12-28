# EcoLink 0.4.0

| File | For |
| --- | --- |
| [`EcoLink-0.4.0-android.apk`](EcoLink-0.4.0-android.apk) | Android 15 or later, 64-bit ARM |
| [`EcoLink-0.4.0-win-x64.exe`](EcoLink-0.4.0-win-x64.exe) | Windows 11, Intel or AMD |
| [`EcoLink-0.4.0-win-arm64.exe`](EcoLink-0.4.0-win-arm64.exe) | Windows 11 on ARM |
| [`EcoLink-0.4.0-linux-x64.deb`](EcoLink-0.4.0-linux-x64.deb) | Ubuntu, Debian, Mint and relatives, Intel or AMD |
| [`EcoLink-0.4.0-linux-x64.tar.gz`](EcoLink-0.4.0-linux-x64.tar.gz) | Every other Linux with glibc 2.31 or later, Intel or AMD |
| [`EcoLink-0.4.0-linux-arm64.deb`](EcoLink-0.4.0-linux-arm64.deb) · [`.tar.gz`](EcoLink-0.4.0-linux-arm64.tar.gz) | The same for 64-bit ARM |
| [`SHA256SUMS.txt`](SHA256SUMS.txt) | Checksums of all files |
| [`THIRD-PARTY-NOTICES.txt`](THIRD-PARTY-NOTICES.txt) | Licences of the software in the Windows app and the shared core. The Linux packages contain their own list |

**[How to install them, step by step](../docs/INSTALL.md)** · [How to use EcoLink](../docs/USER-GUIDE.md)

> [!IMPORTANT]
> The versions for **ARM PCs** (Windows and Linux) are built and checked, but have never been started on a real device. The Linux
> version for x64 was tried inside WSL 2 only. Please [tell us](https://github.com/Koushik-16/Ecolink/issues) how it works for you.

## New in 0.4.0

- **Full control of cameras:** take photos and record videos with the camera of another device. Choose the lens, zoom, focus with a tap, and set
  brightness, white balance, light and flash. The front camera opens again. The cameras of Windows and Linux PCs can be used too.
- **Play your sound anywhere:** send what one device plays to another one, or to several. Over Wi-Fi in high resolution without compression, over
  Bluetooth compressed when there is no Wi-Fi.
- **The PC as a Bluetooth speaker** of a phone, right for videos.
- **Calls:** nobody hears their own voice from another device any more. The device that answers is the one in use, and a call can be transferred.
  Unknown numbers get their name from the contacts of any of your phones. The running call stays in a small card that you can drag to any place.
- **Smooth remote control:** the finger on a mirrored screen is felt at once, also while it moves slowly.
- **Speed of transfers:** see how fast files move, and how long it still takes.
- **Everything at the same time:** screen, camera, sound, calls and files of several devices run side by side, each in its own window. A live picture
  now leaves room for files, and touches go before both.
- **More stable:** a short interruption no longer changes the pages, closes windows or ends the sound. Lists, notices and the map
  of the PC apps no longer jump or flicker.
- **You decide:** a PC asks each time before another device may use its camera or microphone, and always shows who uses them.

What does not work, and why, is written under [Limitations](../docs/LIMITATIONS.md), for example for the sound of calls.

## Updating

Install the new version over the old one; paired devices and settings stay. 0.4.0 also works with 0.2.0 and later. The new features need it on
both devices. Version 0.1.0 is too old and cannot connect any more.
