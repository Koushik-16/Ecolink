# EcoLink 0.2.0

| File | For |
| --- | --- |
| `EcoLink-0.2.0-android.apk` | Android 15 or later, 64-bit ARM |
| `EcoLink-0.2.0-win-x64.exe` | Windows 11, x64 |
| `SHA256SUMS.txt` | Checksums of both |
| `THIRD-PARTY-NOTICES.txt` | Licences of the software in the Windows app and the shared core |

> **Updating from 0.1.0:** update every device. Version 0.2.0 uses a post-quantum key exchange and does not connect to 0.1.0.
> Your devices stay paired.

## Check the files

Windows (PowerShell): `Get-FileHash .\EcoLink-0.2.0-win-x64.exe` · Linux and macOS: `sha256sum -c SHA256SUMS.txt`

## Android

1. Open the APK on the phone or tablet, and allow your browser or file manager to install apps.
2. Google Play Protect may warn, because the app does not come from the Play Store.
3. For text messages and remote control, Android blocks the permission at first for apps from outside the store. Open the
   app info of EcoLink, tap ⋮ and choose **Allow restricted settings**.
4. If the device goes offline while locked, allow EcoLink to run in the background when it asks.

The app is signed with the key of this project. Updates install only if they carry the same signature.

## Windows

The program is **not signed** with a certificate. Windows shows "Windows protected your PC" and an unknown publisher; after
checking the checksum, choose **More info → Run anyway**. Then allow EcoLink in the Windows firewall for private networks,
or your devices will not find the PC.
