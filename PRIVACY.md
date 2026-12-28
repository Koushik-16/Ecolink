# Data and privacy

[← Overview](README.md) · [How to use](docs/USER-GUIDE.md) · [Privacy](PRIVACY.md) · [Security](SECURITY.md)

<img src="docs/images/private.svg" width="100%" alt="Data goes only from one of your devices to another, encrypted from end to end">

*EcoLink 0.4 for Android, Windows and Linux. Last changed: 28 December 2026.*

**In short: EcoLink collects nothing. There is no account, no server of ours, no advertising and no statistics. Your
data goes only from one of your own paired devices to another, encrypted.**

| | |
| --- | --- |
| 🚫 **Not collected** | Anything. The developer receives nothing |
| 📱 **Stays on your devices** | Paired devices, settings, activity log, history of the clipboard |
| 🔁 **Goes between your devices** | Only what you send, and what you have allowed |
| 🗑️ **How to delete it** | Remove the device, clear the log, or uninstall EcoLink |

## What the developer receives

Nothing. The apps contain no analytics, no crash reports, no advertising identifiers and no address of a server.
The developer cannot see who uses EcoLink, or which devices are linked.

## What your devices send to each other

Only between devices that you have paired by QR code, or that your own PCs have introduced to each other:

| Data | When | Kept by the receiving device |
| --- | --- | --- |
| Device name, model, kind, app version, public keys, network addresses | When pairing and connecting | Until you remove the device |
| Battery, charging, volume, do-not-disturb, name of connected headphones and sound outputs, title of what plays | While connected | No |
| Names of the commands that you have set up on the PC. Never what they start | While connected, if you allow commands | No |
| Movements, keys and texts from the touchpad, keyboard, slide and drawing pages | While you use them | No |
| A photo that another device has asked for | Only after you take it in your camera app | Yes, as a file |
| Files, folders and photos | When you send them, or switch on automatic sending | Yes, as files in the folder you chose |
| File names, previews and contents of shared folders | When you look through the other device | Only what you open or save |
| Clipboard text and pictures | When you send the clipboard | The last 100 texts, encrypted; never those marked as sensitive |
| Notifications, also those of the PC on Android devices | After you allow access to notifications | No |
| Contacts, recent calls, blocked numbers, current calls | After you allow calls, contacts and recent calls, each on its own | No |
| Text messages with their pictures, names of the SIM cards | After you allow text messages (direct download only) | No |
| Names and icons of installed apps | When the list of apps is opened | No |
| Screen, camera, microphone, sound | Only while you share it. Android shows this at all times. A PC asks its user before it shares camera or microphone, and shows who uses them | No |
| Photos and videos taken with the camera of another device | When you press the button while its camera is shared | Yes, as files. A PC whose camera was used keeps a copy in the folder `Camera` of the received files, so that its user can see them |

"No" means: kept in memory while it is needed, and never written to storage by EcoLink on Android. The Windows app
is described [below](#what-is-stored-on-the-windows-pc), and [the Linux app](#what-is-stored-on-the-linux-pc) too.

## What is stored on the Android device

| Data | Protection | Kept |
| --- | --- | --- |
| Private keys and list of paired devices | AES-256-GCM with a key in the Android Keystore, in secure hardware where the device has it | Until you remove EcoLink |
| Activity log: time, kind of event, device, size, duration. No file names, no contents, no phone numbers | Database encrypted with SQLCipher | 90 days, or until you clear it |
| Clipboard history | Same database | Last 100 texts, or until you clear it |
| The last photo that another device has asked for | Private storage of the app | Until the next one, or until Android clears the cache |
| Settings, chosen folders, and in the phone app speed dial, notes, reminders, quick replies and the SIM card for a person | Private storage of the app | Until you change them |

EcoLink is excluded from Android's cloud backup and from copying to a new phone. Uninstalling it deletes all of this.
Received files stay, because they are yours.

## What is stored on the Windows PC

Everything is in `%LOCALAPPDATA%\EcoLink`, unless the table names another folder:

| Data | Protection | Kept |
| --- | --- | --- |
| Paired devices: name, model, public keys, last addresses, hardware address for waking | `ecolink.db`, encrypted with SQLCipher | Until you remove the device |
| Settings, folder choices, favourites, speed dial, notes, reminders, quick replies | Same database | Until you change them |
| Activity log: kind of event, device, time | Same database | 90 days, or until you clear it |
| Clipboard history of texts | Same database | Until you clear it |
| Key of the database, `db.key` | Wrapped by a key in the TPM, or by DPAPI for your Windows account | With the database |
| Commands, and what they start | Same database | Until you delete them |
| If **files in Windows Explorer** is switched on: names, sizes and dates of the device's files, and copies of those you opened, in `%USERPROFILE%\EcoLink devices` | **Not encrypted** by EcoLink | Until you switch it off or unpair the device; renewed at every start. A file that a program has open at that moment stays until you close it and switch this on and off again |
| Technical errors, `errors.log`. Contains no messages or contacts on purpose, but can contain file paths. It is never sent | **Not encrypted** | The newest 2 MB, or until you delete it |
| Position of the window, `window.txt`, and icons of apps that sent notifications, `icons\` | **Not encrypted** | At most 300 icons, or until you delete them |
| The old database after "Start fresh", `backup-…` | Encrypted | Until you delete it |

Contacts, calls, text messages and notifications of the phone are only in memory, and gone when EcoLink closes. If you let
EcoLink show the notifications of the PC on your devices, it reads them every 2 seconds and keeps them only in memory. Received and
synchronised files are ordinary files in the folder you chose. Delete the folders above to remove everything else.

## What is stored on the Linux PC

Everything is in `~/.local/share/ecolink`, which only your user can open:

| Data | Protection | Kept |
| --- | --- | --- |
| Paired devices, settings, notes, reminders, commands, activity log, clipboard history | `ecolink.db`, encrypted with SQLCipher | As on Windows |
| Key of the database, `db.key` | Only your user can read the file. It is **not** protected further | With the database |
| Technical errors, `errors.log`, and icons of apps that sent notifications, `icons/` | **Not encrypted** | At most 2 MB of errors and 300 icons |
| Whether EcoLink starts with your session | `~/.config/autostart/ecolink.desktop` | Until you turn it off |

The clipboard history leaves out texts that a password manager has marked as secret.

## Permissions on Android

Each one is optional unless marked. Without it only that feature is missing.

| Permission | Used for |
| --- | --- |
| Network, local network, multicast (**needed**) | Finding and reaching your devices |
| Run in the foreground, start with the device, keep awake | Staying connected while locked, reminders |
| Ignore battery optimisation (direct download only) | Staying connected where the brand stops apps |
| Notifications | Incoming calls, transfers, wake-up calls, pings, low batteries, notifications of the PC |
| Bluetooth | Links without Wi-Fi, wake-up calls. Never used to find your position |
| Camera | Scanning the QR code, sharing the camera, taking a photo for another device |
| Microphone | Sharing the microphone |
| Photos, videos, music | Showing them to your other devices, sending new photos |
| Contacts (read, change) | Names of callers, search; favourites that you mark |
| Phone, call log (read, change) | Calls from other devices, recent calls; deleting entries when you ask for it |
| Text messages (direct download only) | Reading and sending texts from your other devices, with the SIM card you choose |
| Access to notifications | Showing and answering them on other devices, music controls |
| Do not disturb | Switching it on and off from another device |
| Display over other apps | Opening an app or the camera here from another device, the movable card of a running call |
| Accessibility (direct download only) | Mouse and keyboard of the PC, only while you share the screen with it. EcoLink does not read other apps with it |

## Your choices

- Turn off whole features under **Settings > Features**, on each device. Then nothing of them is sent or shown.
- Disconnect a device for a while, or remove it. Removing it also removes this one there.
- Withdraw any permission in the Android settings.
- Clear the activity log and the clipboard history in the app. The log can be exported before.
- Uninstalling deletes everything that EcoLink has stored, except received files.

EcoLink never sells or passes on data, and is not directed at children. A device that you pair can see whatever you
allow it. Please pair only devices that you trust, and only read other people's messages with their consent.

Changes to this page are visible in the history of this repository. Questions:
[open an issue](https://github.com/Koushik-16/Ecolink/issues). Please do not put personal data in it.
