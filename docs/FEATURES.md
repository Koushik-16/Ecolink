# Features

[← Overview](../README.md) · [How to use](USER-GUIDE.md) · **Features** · [Limitations](LIMITATIONS.md)

Features need the permission that belongs to them; see [Data and privacy](../PRIVACY.md#permissions-on-android).

## What works on which system

| | Android | Windows | Linux |
| --- | :---: | :---: | :---: |
| Pair, connect by itself, any hotspot, ways through other devices | ✅ | ✅ | ✅ |
| Send and receive files and folders, keep folders in step | ✅ | ✅ | ✅ |
| Look through another device, photos with previews | ✅ | ✅ | ✅ |
| Clipboard with history | ✅ ¹ | ✅ | ✅ |
| See and answer notifications of a phone | ✅ | ✅ | ✅ |
| Calls, contacts and recent calls of a phone | ✅ | ✅ | ✅ |
| Text messages of a phone | ✅ | ✅ | ✅ |
| See and control the screen of an Android device | ✅ ² | ✅ | ✅ |
| Hear another device, control its music | ✅ | ✅ | ✅ |
| Play the sound of this device on another one, in high resolution over Wi-Fi or compressed over Bluetooth | ✅ | ✅ | ✅ ⁵ |
| Be a Bluetooth speaker for a phone, also without EcoLink on the phone | – ⁶ | ✅ | ✅ |
| Use and control the camera of another device, with photos and videos | ✅ | ✅ | ✅ |
| Share the own camera and microphone | ✅ | ✅ | ✅ |
| Be speaker and microphone of a phone call | – ⁶ | – ⁶ | ✅ ⁷ |
| Be controlled: touchpad, keyboard, commands, volume | – | ✅ | ✅ ³ |
| Show its own notifications on other devices | ✅ | ✅ | – |
| Files of a phone in the file manager | – | ✅ | – |
| Bluetooth as a way, ringing over Bluetooth | ✅ | ✅ | – |
| Move Bluetooth headphones | ✅ ⁴ | ✅ | – |
| Switch features on and off, notices with solutions, connection map | ✅ | ✅ | ✅ |

¹ Sending needs a tap, because Android lets no app read the clipboard in the background. ² Seeing yes; control needs a PC.
³ The desktop must allow it: GNOME and KDE Plasma do. ⁴ Moves the sound, not the headphones. ⁵ Over Wi-Fi only.
⁶ The system does not allow it to an app. ⁷ Over Bluetooth, if the sound server supports it.

## Devices

- Pair by QR code, without an account. A PC can introduce its devices to each other, so that not every pair has to be scanned.
- Groups of up to 15 devices, with any number of PCs, Windows and Linux mixed.
- A map shows how everything is connected: directly, over Bluetooth or through another device, and in which direction files move.
- Turn off what you do not use: 14 groups of features, on each device for itself. The others then no longer show it.
- Notices say what is wrong, with possible causes and buttons that fix it: firewall, Bluetooth, VPN, missing permissions, weak
  connection, full storage.
- A home page with all devices, their battery and connection, and a control panel for each one that shows only what the
  two can do together.
- Works in any Wi-Fi, or on the hotspot of any one device: PC, tablet or phone. It needs no internet.
- Works across networks: if some devices are on the Wi-Fi and others on a hotspot, a device that reaches both passes the
  connection on, also over Bluetooth. It cannot read what it passes on.
- Always takes the fastest way, and changes to a better one without interrupting messages, files or live streams.
- Connects again by itself after a restart, a lost network, or when a device wakes up. Stays connected while locked.
- Disconnect a device for a while, or remove it on both sides.
- Every connection has a post-quantum key exchange (ML-KEM-768 together with X25519).
- Send a ping to check the connection. Get a notice when another device has a low battery.
- The PC can lock itself about 40 seconds after a device that you choose is gone.
- Quick actions for every device in the tray menu of the PC.
- Ring a device to find it, even if it sleeps, as long as it is within Bluetooth range.
- Without a common Wi-Fi: calls, messages, notifications, clipboard and small files over Bluetooth.

## Files

- Send files, photos and whole folders in both directions, also through Android's Share menu.
- Continues after an interruption, and waits for a device that is away.
- Look through photos, videos, music and chosen folders of another device, with previews and a gallery.
- Choose the folder for received files.
- See the speed and the time that is left, for each file and for all together.
- Ask the phone to take a photo; it arrives as a file.
- On Windows: files of a device in Windows Explorer (read only), and **Send to > EcoLink**. Both are off at first.
- Web links that a device sends open in the browser of the PC.
- Send new photos automatically. Keep folders in step.

## Calls

From the PC or another Android device:

- See who is calling; answer, decline, end, hold, mute, and use the number keys.
- Start calls from the contacts and recent calls of the phone, with a choice of SIM card.
- Move the control of a running call to another device. The device that answers is the one you use: all others stop ringing, and no other
  device plays what is said in the room.
- The running call stays in a small card on top of everything. Drag it to any place; it appears there again.
- See the name of the caller, also if only another one of your phones knows the number.

EcoLink can also be the phone app of an Android phone:

- Recent calls with filters, favourites, contacts, search by name, number or the letters on the keys.
- Speed dial, notes about people, reminders to call back, a fixed SIM card for a person.
- Decline with a message, silence, second call, conferences with single members to talk to or remove.
- Block numbers. Let unknown callers ring, silence them, or decline them.
- Turn the phone over to silence it, say who is calling, vibrate when the other side answers.

## Messages and notifications

- Read conversations of the phone and answer from the PC or tablet, with a choice of SIM card. Pictures in messages are
  shown (edition from this repository).
- See notifications of another device, answer or remove them, with rules for each app.
- See notifications of a Windows PC on phone and tablet (off at first), and dismiss them there.
- Control music and videos that play on another device, and choose between several players.

## Screens, cameras and control

- See the screen of an Android device on the PC or on another Android device.
- Several pictures at once: on Android, a picture goes on in a small window that you can drag while you open another one.
- Open a single app of the phone from the other device.
- Use the cameras of another device from afar, those of a PC too: choose the lens, zoom, focus by a tap, brightness, white balance,
  light and flash.
- Take photos and record videos with sound there. They arrive here like any other file, in the quality of that camera.
- Control the shared screen with the PC's mouse and keyboard (edition from this repository). The device feels every movement of
  the finger at once, also slow drags and flings.

## Control the PC from a phone or tablet

Off until the user of the PC allows it for that device.

- Touchpad: move, click, right click, scroll, drag. Keyboard with Ctrl, Alt, Shift, Win and special keys.
- Slide remote: next, previous, start, black screen, end, and a pointer.
- Drawing pad with the pressure of the pen.
- Volume, mute and choice of the sound output.
- Commands: lock, sleep, hibernate, restart, shut down, and programs or links that you have set up on the PC. Also under Android's
  device controls.

## Sound and headphones

- Hear the sound or the microphone of another device, or send your own sound to any other device, to several at the same time.
- High resolution over Wi-Fi: uncompressed, up to 24 bit and 96 kHz. Over Bluetooth, the sound is compressed with Opus, and it changes
  between the two by itself.
- A Windows or Linux PC can be a real Bluetooth speaker of a phone. Videos stay in step with their picture.
- Speaker and microphone are chosen so that devices next to each other make no echo.
- One pair of Bluetooth headphones for all: EcoLink offers to send the sound to the device that has them. A Windows PC can
  also release and connect them by itself.
- Sound from other devices pauses while the phone rings or has a call.

## Clipboard

- Send text, formatted text and pictures to all devices, also from a tile in the quick settings.
- History of the last 100 texts, encrypted. Sensitive texts are left out.

## Appearance

- Light and dark, layouts for small phones, landscape, tablets and large text, large touch areas and labels for screen readers.

## What has been tested

EcoLink is young. This is the honest state of version 0.4.0:

| Automatic tests | |
| --- | --- |
| Shared core: pairing, connecting, transfers, Bluetooth link, several PCs, ways through other devices, changes of the way under load, 15 devices that all come back at once, strangers in the network, encrypted database | 95 tests |
| PC apps: files, folders, clipboard, messages, calls with two phones, several PCs, switches, notices, control of the PC, live sound and camera, short breaks, damaged and hostile data | 140 tests on Windows, 138 of them also on Linux |
| Two phones and a PC with screens, cameras, sound, microphones, files, touch and a call at the same time, and many features while connections break | 2 of these tests |
| Linux app: each page and its services, the camera with a made-up picture | 18 tests |
| Android app: logic and screens, each screen in six sizes from a small phone to a tablet, also with 14 other devices | 410 tests |

| Tried on real devices | |
| --- | --- |
| PC, vivo T2 Pro 5G (Android 15), Samsung Galaxy A56 and Tab S9 FE (Android 17) connected with each other | ✅ |
| 0.3.0 on the vivo and the tablet together with 0.2.2 on the PC, all connected directly: answers after 7 to 10 ms | ✅ |
| All of them on the hotspot of a phone, also without internet: answers after 3 to 15 ms | ✅ |
| A tablet on the hotspot of the PC, while the PC is on the hotspot of a phone: all connected directly | ✅ With 0.2.2, just before 0.3.0 |
| Two networks at once, connected through a tablet with Bluetooth | ✅ |
| 100 MB from the vivo to the tablet with 0.3.0, over a hotspot: complete and unchanged | ✅ |
| Turning features off and on with 0.3.0: the other device shows it at once | ✅ |
| Recent calls, conversations, photos and videos with previews, the screen of a phone on the tablet | ✅ |
| 0.4.0, camera of the vivo on the tablet: changing 8 times between back and front, a photo (6 MB, 3 seconds), a video with sound (26 MB, 4 seconds) | ✅ |
| 0.4.0, at the same time: screen, camera and sound of the vivo on the tablet, and a file of 100 MB with 9.3 MB/s, complete and unchanged | ✅ On a 5 GHz hotspot |
| 0.4.0, a song from the storage of the vivo on the tablet, and from the tablet on the vivo | ✅ With 48 kHz. Nobody has judged the quality yet |
| 0.4.0, Wi-Fi gone during a song: it went on over Bluetooth after 5 seconds, and over Wi-Fi again without a gap | ✅ |
| 0.4.0, from the tablet to the vivo at the same time: a song and a file of 100 MB, complete and unchanged | ✅ With weak Wi-Fi: 0.7 MB/s, as fast as a copy without EcoLink |
| 0.4.0, camera of the tablet on the vivo: back, front and a photo | ✅ |
| 0.4.0, touching the mirrored screen: it follows the finger while it moves | ✅ |
| Staying connected while locked | ✅ 3 minutes with a cable attached. A long test on battery is still open |
| Windows and Linux together, 100 MB in both directions at once, restart of each side, and Linux with version 0.2.2 | ✅ On one computer, with Linux inside WSL 2. **Not yet on a separate Linux PC** |

| Not yet tried enough | |
| --- | --- |
| **Windows on ARM and Linux on ARM** | Built, and every file checked for the right processor. **Never started**, because no such PC was here |
| Several PCs with phones and tablets | Automatic tests only |
| Hotspot of a tablet | Automatic tests only |
| Calls, conferences, reminders, text messages, remote control, sharing headphones | Written and tested automatically where possible |
| Windows: camera window with photo, video and other cameras, card during calls, speed of transfers, files in Explorer, commands, volume, input from a phone | With a simulated phone |
| New in 0.4.0: sound with 96 kHz, a PC as Bluetooth speaker, the camera and microphone of a PC, sharing a microphone, a Linux PC as headset for calls, the card during calls on a phone, and everything new between a phone and a real PC | Written and tested automatically where possible. **Not yet tried** on real devices |
| Windows: pen, sleep and shut down by command, locking when a device leaves, notifications of the PC | Written only |

If something fails, please [open an issue](https://github.com/Koushik-16/Ecolink/issues) without personal data.
