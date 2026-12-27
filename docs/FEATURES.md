# Features

**A** = Android phone or tablet, **PC** = Windows 11. Features need the permission that belongs to them; see
[Data and privacy](../PRIVACY.md#permissions-on-android). What cannot work is listed under
[Limitations](LIMITATIONS.md).

## Devices

- Pair by QR code, without an account. The PC can introduce its Android devices to each other, so that not every pair
  has to be scanned.
- Groups of up to 15 devices.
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
- Ask the phone to take a photo; it arrives as a file.
- On the PC: files of a device in Windows Explorer (read only), and **Send to > EcoLink**. Both are off at first.
- Web links that a device sends open in the browser of the PC.
- Send new photos automatically. Keep folders in step.

## Calls

From the PC or another Android device:

- See who is calling; answer, decline, end, hold, mute, and use the number keys.
- Start calls from the contacts and recent calls of the phone, with a choice of SIM card.
- Move the control of a running call to another device.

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
- See notifications of the PC on phone and tablet (off at first), and dismiss them there.
- Control music and videos that play on another device, and choose between several players.

## Screens, cameras and control

- See the screen of an Android device on the PC or on another Android device.
- Open a single app of the phone from the other device.
- Use the phone's camera from afar.
- Control the shared screen with the PC's mouse and keyboard (edition from this repository).

## Control the PC from a phone or tablet

Off until the user of the PC allows it for that device.

- Touchpad: move, click, right click, scroll, drag. Keyboard with Ctrl, Alt, Shift, Win and special keys.
- Slide remote: next, previous, start, black screen, end, and a pointer.
- Drawing pad with the pressure of the pen.
- Volume, mute and choice of the sound output.
- Commands: lock, sleep, hibernate, restart, shut down, and programs or links that you have set up on the PC. Also under Android's
  device controls.

## Sound and headphones

- Hear the sound or the microphone of another device.
- Speaker and microphone are chosen so that devices next to each other make no echo.
- One pair of Bluetooth headphones for all: EcoLink offers to send the sound to the device that has them. A PC can
  also release and connect them by itself.
- Sound from other devices pauses while the phone rings or has a call.

## Clipboard

- Send text, formatted text and pictures to all devices, also from a tile in the quick settings.
- History of the last 100 texts, encrypted. Sensitive texts are left out.

## Appearance

- Light and dark, layouts for small phones, landscape, tablets and large text, large touch areas and labels for screen readers.

## What has been tested

EcoLink is young. This is the honest state of version 0.2.2:

| | State |
| --- | --- |
| Core: pairing, connecting, transfers, Bluetooth link, disconnecting, moving to another network, ways through other devices, changes of the way under load, 15 devices that all come back at once, encrypted database | 88 automatic tests |
| Post-quantum key exchange | Automatic tests, also with lost packets, and connections with OpenSSL 4.1.0 in both directions. PC, phone and tablet connected with each other after the update from 0.1.0, still paired |
| Android: logic and screens, each screen in six sizes from a small phone to a tablet, also with 14 other devices | 313 automatic tests |
| Two phones, a tablet and a PC on the hotspot of one of the phones | Tried on the devices: all connected with each other, answers after 3 to 15 ms |
| Two networks at once | Tried: a phone on the router and one with a hotspot, connected through a tablet with Bluetooth. Through a PC or without Bluetooth: automatic tests only |
| Hotspot of a PC or a tablet | Automatic tests only, **not yet tried** |
| PC, vivo T2 Pro 5G (Android 15), Samsung Galaxy A56 and Tab S9 FE (Android 17) connected together | Tried on the devices |
| Recent calls, conversations and video previews on another device, watching the screen of a phone on the tablet | Tried on the devices |
| Staying connected while locked | Phone and tablet locked for over 3 minutes with a cable attached: no interruption. A long test on battery is still open |
| Calls, conferences, reminders, screening of callers, text messages, remote control, sharing headphones, Bluetooth link between real devices | Written and checked by automatic tests where possible, **not yet tried enough on real devices** |

| Windows | State |
| --- | --- |
| Files with pause and resume, folders, clipboard, messages, calls with two phones, disconnecting, ways through other devices, commands and control of the PC | 77 automatic tests |
| Files in Windows Explorer, commands, volume and sound outputs, ping, pictures in messages, choice of SIM, input from a device | Tried with a simulated phone, **not yet with a real one** |
| Pen, sleep and shut down by command, locking when a device leaves, notifications of the PC | Written, **not yet tried** |
| Pairing, reconnecting, recent calls, photos with previews | Tried with a real phone and tablet |
| Bluetooth link to a real phone, switching headphones, sound while mirroring, blocking and deleting from the PC, choice of the video format | Written, **not yet tried on real devices** |

If something fails, please [open an issue](https://github.com/Koushik-16/Ecolink/issues) without personal data.
