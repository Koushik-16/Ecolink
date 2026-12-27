# EcoLink 0.2.2 for Android and Windows

| File | For |
| --- | --- |
| `EcoLink-0.2.2-android.apk` | Android 15 or later, 64-bit ARM |
| `EcoLink-0.2.2-win-x64.exe` | Windows 11, x64 |
| `SHA256SUMS.txt` | Checksums of both |
| `THIRD-PARTY-NOTICES.txt` | Licences of the software in the Windows app and the shared core |

> **Updating from 0.1.0:** update every device. Versions from 0.2.0 on use a post-quantum key exchange and do not connect to 0.1.0.
> Your devices stay paired.

New in 0.2.2:

- Fixed: when the PC used the hotspot of a phone and shared its own hotspot too, a device on the PC's hotspot could take
  over the connections of the PC. The others still showed it as connected.
- A connection that works in one direction only is no longer shown as connected.
- Groups of up to 15 devices, with a map and lists that stay easy to read.
- Names no longer overlap or touch the edge in the map of small phones.

New in 0.2.1:

- Any device can be the hotspot for all others: PC, tablet or phone.
- Devices in different networks connect through one that reaches both, and always over the fastest way.
- Both sides show the same state and response time.
- Layouts for small phones, large text, landscape and tablets, and for narrow windows on the PC.
- Status, storage and permissions update by themselves. A lost device is noticed after 12 seconds, a restarted one
  is usually back within 10.
- Recent calls can be allowed without making EcoLink the phone app (**Settings > Calls > Recent calls** on the phone).

Update every device for the hotspots and the ways through others. Otherwise 0.2.2 works together with 0.2.0 and 0.2.1.

## Check the files

Windows (PowerShell): `Get-FileHash .\EcoLink-0.2.2-win-x64.exe` · Linux and macOS: `sha256sum -c SHA256SUMS.txt`

## Android

1. Open the APK on the phone or tablet, and allow your browser or file manager to install apps.
2. Google Play Protect may warn, because the app does not come from the Play Store.
3. For text messages and remote control, Android blocks the permission at first for apps from outside the store. Open the
   app info of EcoLink, tap ⋮ and choose **Allow restricted settings**.
4. If the device goes offline while locked, allow EcoLink to run in the background when it asks.

The app is signed with the key of this project. Updates install only if they carry the same signature.

## Windows

The program is **not signed** with a certificate. Windows shows "Windows protected your PC" and an unknown publisher; after
checking the checksum, choose **More info → Run anyway**. Then allow EcoLink in the Windows firewall for private and public
networks (Windows often counts a hotspot as public), or your devices will not find the PC.
