# EcoLink 0.3.0

| File | For |
| --- | --- |
| [`EcoLink-0.3.0-android.apk`](EcoLink-0.3.0-android.apk) | Android 15 or later, 64-bit ARM |
| [`EcoLink-0.3.0-win-x64.exe`](EcoLink-0.3.0-win-x64.exe) | Windows 11, Intel or AMD |
| [`EcoLink-0.3.0-win-arm64.exe`](EcoLink-0.3.0-win-arm64.exe) | Windows 11 on ARM |
| [`EcoLink-0.3.0-linux-x64.deb`](EcoLink-0.3.0-linux-x64.deb) | Ubuntu, Debian, Mint and relatives, Intel or AMD |
| [`EcoLink-0.3.0-linux-x64.tar.gz`](EcoLink-0.3.0-linux-x64.tar.gz) | Every other Linux with glibc 2.31 or later, Intel or AMD |
| [`EcoLink-0.3.0-linux-arm64.deb`](EcoLink-0.3.0-linux-arm64.deb) · [`.tar.gz`](EcoLink-0.3.0-linux-arm64.tar.gz) | The same for 64-bit ARM |
| [`SHA256SUMS.txt`](SHA256SUMS.txt) | Checksums of all files |
| [`THIRD-PARTY-NOTICES.txt`](THIRD-PARTY-NOTICES.txt) | Licences of the software in the Windows app and the shared core. The Linux packages contain their own list |

**[How to install them, step by step](../docs/INSTALL.md)** · [How to use EcoLink](../docs/USER-GUIDE.md)

> [!IMPORTANT]
> The versions for **ARM PCs** (Windows and Linux) are built and checked, but have never been started on a real device. The Linux
> version for x64 was tried inside WSL 2 only. Please [tell us](https://github.com/Koushik-16/Ecolink/issues) how it works for you.

## New in 0.3.0

Compared with 0.2.1, the last published version:

- **Linux:** a complete app for x64 and ARM64.
- **Windows on ARM:** a version of its own.
- **Up to 15 devices and several PCs:** any number of them, Windows and Linux mixed. Scan the code of the other PC, or paste it.
- **Your choice:** turn each feature on or off on every device. The others then no longer show it.
- **Notices that help:** EcoLink says what is wrong, names possible causes, and offers a button that fixes it, for example for the firewall,
  Bluetooth or a missing permission.
- **A live map:** see how your devices are connected, directly, over Bluetooth or through another device, and which way files move.
- **More robust:** works on the hotspot of any device, also without internet, and a device on the hotspot of the PC no longer loses its
  connection. A connection that has become silent is replaced after 10 instead of 30 seconds. A device that you disconnected stays disconnected
  after a restart.
- **More secure:** strangers in the network cannot use up the connections; one damaged message can no longer end the app; received files are
  treated like downloads; the pairing code is left out of screenshots and recordings.
- **New documentation** with pictures.

## Updating

Install the new version over the old one; paired devices and settings stay. 0.3.0 also works with 0.2.0 and later, but several PCs
need it on each PC. Version 0.1.0 is too old and cannot connect any more.
