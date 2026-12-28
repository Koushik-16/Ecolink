# Install EcoLink

[← Overview](../README.md) · **Install** · [How to use](USER-GUIDE.md)

Install EcoLink on every device that you want to connect. All of them should have the same version.

| I have … | Go to |
| --- | --- |
| an Android phone or tablet | [Android](#android) |
| a PC with Windows 11 | [Windows](#windows) |
| a PC with Ubuntu, Debian, Linux Mint or another Linux | [Linux](#linux) |

## Android

*Android 15 or later, 64-bit ARM. That is nearly every phone and tablet with Android 15.*

1. On the phone or tablet, download **[EcoLink-0.4.0-android.apk](../releases/EcoLink-0.4.0-android.apk)** (on the page that opens, tap
   the download button).
2. Open the file. Android asks once whether your browser or file manager may install apps: allow it.
3. Tap **Install**. Google Play Protect may warn, because the app does not come from the Play Store.
4. Open EcoLink. It explains each permission when it is needed; you can say no to any of them.

> [!TIP]
> **A switch is grey, or Android blocks it?** That happens with text messages and remote control in apps from outside the
> store. Open the **App info** of EcoLink in the Android settings, tap **⋮** and choose **Allow restricted settings**.

> [!TIP]
> **Goes offline when locked?** Some brands stop apps to save power. Tap **Stay online** in the notice that EcoLink shows, and
> allow background use if your phone has a switch for it.

## Windows

*Windows 11. There is nothing to install: EcoLink is one file that you can keep anywhere.*

1. Download the file for your processor:
   - **Intel or AMD** (nearly every PC): **[EcoLink-0.4.0-win-x64.exe](../releases/EcoLink-0.4.0-win-x64.exe)**
   - **ARM**, such as Snapdragon X: **[EcoLink-0.4.0-win-arm64.exe](../releases/EcoLink-0.4.0-win-arm64.exe)**

   *Settings > System > About > System type* tells you which one you have.
2. Move it to a folder where it can stay, for example `Documents\EcoLink`, and open it.
3. Windows shows **"Windows protected your PC"**, because the file is not signed with a paid certificate.
   [Check the file](#check-the-files) if you like, then choose **More info > Run anyway**.
4. Windows Firewall asks whether EcoLink may communicate. Allow it for **private and public** networks: Windows often
   counts a hotspot as public.

> [!NOTE]
> **Did you miss the question of the firewall?** EcoLink notices it and shows a warning with the button **Allow EcoLink**.
> Windows then asks for an administrator. The rule lets in only devices of your local network.

To start EcoLink together with Windows, turn on **Settings > Start with Windows** in EcoLink.

## Linux

*A desktop with X11 or Wayland, and glibc 2.31 or later: Ubuntu 20.04, Debian 11, Fedora 32 or newer.*

Which processor? `uname -m` says `x86_64` (take the files with **x64**) or `aarch64` (**arm64**).

### Ubuntu, Debian, Linux Mint and relatives

Download **[EcoLink-0.4.0-linux-x64.deb](../releases/EcoLink-0.4.0-linux-x64.deb)** and install it in the folder of the download:

```sh
sudo apt install ./EcoLink-0.4.0-linux-x64.deb
```

### Every other distribution

Download **[EcoLink-0.4.0-linux-x64.tar.gz](../releases/EcoLink-0.4.0-linux-x64.tar.gz)**. It installs for your user only, without
administrator rights:

```sh
tar -xzf EcoLink-0.4.0-linux-x64.tar.gz
./ecolink/install.sh
```

Then start **EcoLink** from the menu, or type `ecolink`.

### Helper programs

EcoLink uses three small programs that most desktops already have. If one is missing, EcoLink says so and offers to install it.

| Program | Package | For |
| --- | --- | --- |
| `ffmpeg` | `ffmpeg` | Screens and cameras of other devices, sharing the camera of the PC, scanning a code with it |
| `pactl` | `pulseaudio-utils` | Sound and volume (also with PipeWire) |
| `xdg-open` | `xdg-utils` | Opening files and links |

### Firewall

If a firewall is on, let UDP port 47800 in. EcoLink offers this with a button, or do it yourself:

```sh
sudo ufw allow 47800/udp                                                   # Ubuntu, Mint
sudo firewall-cmd --permanent --add-port=47800/udp && sudo firewall-cmd --reload   # Fedora, openSUSE
```

## Check the files

You can compare a download with [SHA256SUMS.txt](../releases/SHA256SUMS.txt), to be sure that it arrived unchanged:

| System | Command |
| --- | --- |
| Windows (PowerShell) | `Get-FileHash .\EcoLink-0.4.0-win-x64.exe` |
| Linux | `sha256sum -c SHA256SUMS.txt --ignore-missing` |

## Update

Your paired devices and settings stay.

- **Android:** open the new APK. It installs only if it carries the same signature as the old one.
- **Windows:** close EcoLink in the notification area (right-click its icon, **Quit**), and replace the file. The firewall may ask again.
- **Linux:** close EcoLink, and install the new package in the same way.

Version 0.4.0 also talks to 0.2.0 and later. Several PCs, and the ways through other devices, need 0.3.0 or later on all of
them. Version 0.1.0 is too old: it does not know the post-quantum key exchange.

## Remove

| System | How | What else can be deleted |
| --- | --- | --- |
| Android | Hold the icon, **Uninstall** | Nothing: Android deletes everything but received files |
| Windows | In EcoLink, turn off **Start with Windows** and the entry in the **Send to** menu, quit it, and delete the file | `%LOCALAPPDATA%\EcoLink` |
| Linux, .deb | `sudo apt remove ecolink` | `~/.local/share/ecolink`, `~/.config/autostart/ecolink.desktop` |
| Linux, .tar.gz | `~/.local/share/ecolink-app/install.sh --remove` | The same two |

Remove the device from your other devices too. What is stored where: [Data and privacy](../PRIVACY.md).

**Next: [connect your first devices →](USER-GUIDE.md)**
