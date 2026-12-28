# How to use EcoLink

[← Overview](../README.md) · [Install](INSTALL.md) · **How to use**

| Start | Every day | Good to know |
| --- | --- | --- |
| [Connect two devices](#connect-two-devices) | [Files](#files) | [Choose what each device may do](#choose-what-each-device-may-do) |
| [The map of your devices](#the-map-of-your-devices) | [Calls](#calls) | [Several PCs](#several-pcs) |
| [Without a common Wi-Fi](#without-a-common-wi-fi) | [Messages and notifications](#messages-and-notifications) | [When something does not work](#when-something-does-not-work) |
| | [Screens and cameras](#screens-and-cameras) | [A lost or sold device](#a-lost-or-sold-device) |
| | [Control the PC from the phone](#control-the-pc-from-the-phone) | |
| | [Sound, music and headphones](#sound-music-and-headphones) | |
| | [Clipboard](#clipboard) | |

## Connect two devices

<img src="images/pairing.svg" width="100%" alt="1. Show the code. 2. Scan it. 3. Connected.">

1. Connect both devices to the same Wi-Fi, or to the hotspot of one of them. Internet is not needed.
2. On the PC, choose **Pair a device**. On Android, choose **Add device**. A QR code appears.
3. Scan it with the other device, and check the name that it shows.

<p align="center"><img src="images/linux-pairing.png" width="70%" alt="The pairing code on a Linux PC"></p>

You do this once. After that the devices find each other after a restart, in another Wi-Fi and on every hotspot.

- **Is the camera broken?** Choose **Copy code as text** on the PC and **Paste the code instead** on the other device.
- **More devices:** scan the code of your PC with each one. The PC then introduces them to each other, so you do not have to
  pair every two of them. You can turn that off: **Settings > Connect my devices to each other**.
- **The code is a secret.** Whoever scans it is connected. It ends after 2 minutes, works once, and does not appear in screenshots
  of Windows and Android. Never send it to anybody.

## The map of your devices

The first page shows all devices around the one you are using, and how they are connected.

<p align="center"><img src="images/windows-devices.png" width="85%" alt="The Devices page on Windows"></p>

| On the map | Means |
| --- | --- |
| Solid line | Connected over Wi-Fi, a hotspot or a cable |
| Dotted line | Connected over Bluetooth |
| Line through another device | That device is in both networks and passes everything on. It cannot read it |
| Small faint dots in both directions | Connected and quiet: both sides can send at any time |
| Bright dots moving one way | A file or a live picture is on its way in this direction |
| Grey, without a line | Not reachable at the moment, or disconnected by you |

<p align="center"><img src="images/android-map.png" width="45%" alt="The map on Android: through another device, over Bluetooth, and with a file on its way"></p>

The dots do not move if animations are turned off in Windows (**Settings > Accessibility > Visual effects > Animation
effects**) or on your phone.

**Click a device** to open its page, with everything the two devices can do together:

<p align="center"><img src="images/windows-device.png" width="85%" alt="The page of a phone on Windows, with a notice and its possible causes"></p>

- **Disconnect** separates a device until you connect it again. It stays paired.
- **Ring** lets a device ring until you find it. It also reaches a sleeping device within Bluetooth range.

## Without a common Wi-Fi

<img src="images/ways.svg" width="100%" alt="Same Wi-Fi or hotspot; through another device; Bluetooth">

- **Hotspot:** turn on the hotspot of any device, PC, tablet or phone, and join it with the others. Mobile data can stay off.
- **Two networks:** if some devices are on the Wi-Fi and others on a hotspot, a device that reaches both connects them.
- **Bluetooth:** pair the devices once in the Bluetooth settings of the system too. Then calls, messages, notifications, the clipboard
  and files up to 20 MB work without any network, and sound in lower quality. Live pictures need Wi-Fi. Not available on Linux.

You do not have to choose. EcoLink takes the fastest way, and changes when a better one appears.

## Files

| I want to … | How |
| --- | --- |
| send files or folders from a PC | Open the device and choose **Send files**, or drop them onto the window |
| send from Windows Explorer | Turn on **Settings > Show EcoLink under "Send to"**, then right-click > **Show more options** > **Send to** |
| send from Android | Use **Share** in any app and choose **EcoLink**, or **Send** in EcoLink |
| look through another device | **Files** or **Photos**. On Android, first choose what others may see: **Settings > Files** |
| see a phone in Windows Explorer | Open the device on the PC and turn on **Show its files in Windows Explorer** (read only) |
| keep a folder in step | **Files > Sync a folder** on the PC. New and changed files are copied by themselves; nothing is ever deleted |
| choose where files arrive | **Settings > Save received files in** |

An interrupted transfer continues by itself, also after a restart. Under **Transfers** you see its speed and the time that is left, and can
pause, continue and cancel it.

> [!NOTE]
> A program that another device has sent is not started with a click: EcoLink only shows it in its folder. Windows also treats
> received files like downloads from the internet.

## Calls

<p align="center">
  <img src="images/windows-phone.png" width="68%" alt="The Phone page on Windows">
  <img src="images/android-dialer.png" width="24%" alt="The phone app on Android">
</p>

Your PC and tablets can show who is calling, answer, decline, and start calls. **You talk on the phone**, or with the
headphones that are connected to it. Only a Linux PC can also be the microphone and speaker itself; see
[Limitations](LIMITATIONS.md#calls) for the reasons.

While a call runs, a small card stays on top of all windows, with buttons to end, mute, hold and **transfer** it. Drag the card to where it does
not disturb you. You can turn it off in the settings.

<p align="center"><img src="images/windows-call.png" width="45%" alt="The small card during a call: hold, end, mute and transfer"></p>

1. On the phone, open **EcoLink > Settings > Calls** and allow **Calls from your other devices**.
2. Allow **Contact names** too, and **Recent calls**, if you want to see them on your other devices.
3. On the PC, open **Phone**. Type a name or a number, or choose somebody from the list.

For hold, mute, conferences, moving the sound to a headset and blocking, choose **Use EcoLink as phone app**. You then also get
favourites, speed dial, notes, reminders and quick replies. You can go back to your old phone app at any time in the Android
settings.

## Messages and notifications

<p align="center"><img src="images/linux-messages.png" width="70%" alt="A conversation on a Linux PC"></p>

- **Text messages:** allow **Text messages on your devices** in the settings of the phone. Then read and write them under **Messages**. The
  phone sends them, at the price of your plan.
- **Notifications:** allow **Show notifications on your PC**. Answer or dismiss them on any device. For each app you can choose
  **Show**, **Hide content** or **Block**.
- **The other way round:** Windows PCs can show their notifications on your phone: **Settings > Show notifications of this PC on my devices**.

## Screens and cameras

<p align="center"><img src="images/windows-camera.png" width="30%" alt="The camera of a phone on Windows while a video is recorded. The picture is a test picture"></p>

- **Mirror screen:** open the phone and choose **Mirror screen**. Android asks on the phone each time; choose the whole screen or one app.
- **Control it** with mouse and keyboard: once, turn on **Settings > Remote control** in EcoLink on the phone.
- **Open an app:** the page of the phone lists its apps. A click opens one there and shows it here.
- **Camera:** choose **Camera** for a live picture. Below it you find photo, video, the other cameras, light and zoom, and under the camera
  settings brightness, white balance and flash. Tap the picture to focus there. Photos and videos arrive like received files.
- **The camera or microphone of a PC** can be used in the same way from a phone, a tablet or another PC. The PC asks its user each time,
  in a notification and in the window of EcoLink:
  **Allow once**, **Always allow** or **Do not allow**. While somebody uses it, EcoLink says so at the bottom of its window, with a button to stop it.

- **Several pictures at once** on Android: when you leave a picture, for example to open another one, it goes on in a small window that you can
  drag. Close it there, or tap it to make it large again.

## Control the PC from the phone

<p align="center"><img src="images/android-touchpad.png" width="30%" alt="Touchpad and keyboard on Android"></p>

Open the PC in EcoLink on the phone, and choose the touchpad. The PC asks once whether this device may control it; nothing happens
until you allow it **on the PC**. You then have a touchpad, a keyboard, a remote for slides, and a drawing pad with pressure.

**Commands** are buttons on your phone for things the PC should do: lock, sleep, restart, or programs and links of your own. Set them
up on the PC under **Settings > Commands**. The phone sees only their names.

## Sound, music and headphones

- **Sound:** choose **Sound** on the page of a device to hear it here. EcoLink chooses speaker and microphone so that there is no echo.
- **The other way round:** in the same place, play the sound of this device on the other one. Over Wi-Fi it is sent uncompressed, and in high
  resolution if both can do it. Without Wi-Fi it goes compressed over Bluetooth.
- **The phone plays too?** Usually it is silent while the other device plays. Some phones, for example of vivo, do not let apps do that.
  EcoLink then tells you to press volume down until the phone is silent. The other device keeps playing.
- **A PC as Bluetooth speaker:** pair the phone with the PC in the Bluetooth settings of both. Then turn on **Use this PC as its Bluetooth speaker** in
  the same place. This is best for videos, because the phone keeps picture and sound together.
- **Music:** see what plays on another device, and pause or skip it.
- **Headphones:** if your Bluetooth headphones are connected to another device, EcoLink offers to send the sound there.

## Clipboard

Copy on one device and paste on another. Between PCs this happens by itself. Android lets no app read the clipboard in the
background: there, use the tile **Send clipboard** in the quick settings, or **Share**. Passwords that a password manager has marked
as secret are not sent by Windows, and never kept in the history.

## Choose what each device may do

<p align="center">
  <img src="images/linux-settings.png" width="62%" alt="The switches on a PC">
  <img src="images/android-features.png" width="28%" alt="The switches on Android">
</p>

Every device has the same switches under **Settings > Features**: files, clipboard, notifications, calls, text messages, screen, apps, camera, sound,
microphone, music, volume, and touchpad with commands. What you turn off works in neither direction, and your other devices no longer
show it for this device.

On the page of a device you also choose what exactly *this* device may do here, for example control the PC.

## Several PCs

Any number of PCs and up to 15 devices altogether can be connected, Windows and Linux mixed. To connect two PCs:

1. On the first PC, choose **Pair a device**.
2. On the second PC, choose **Pair a device > Connect to another PC**. Scan the code with its camera, or copy the code of the first PC and
   paste it.

All devices need version 0.3.0 or later. The first PC then introduces the new one to your phones and tablets, so that you do not have to scan
again. A third PC works in the same way.

## When something does not work

EcoLink looks for problems itself. It shows what is wrong, possible causes, and a button that fixes it where that is possible:

<p align="center"><img src="images/notice.png" width="80%" alt="A notice with possible causes"></p>

<p align="center">
  <img src="images/android-notices.png" width="34%" alt="Notices on Android with buttons that fix the problem">
  <img src="images/android-help.png" width="30%" alt="Help on the page of a device that does not work as expected">
</p>

| What you see | What to do |
| --- | --- |
| **A device is not found at all** | Are both in the same network? Guest and hotel Wi-Fi often keep devices apart: use a hotspot. Turn off a VPN, or allow the local network in it |
| **Phones do not find the Windows PC** | Press **Allow EcoLink** in the notice about the firewall |
| **The phone goes offline when locked** | On the phone, tap **Stay online** in the notice, and allow EcoLink to run in the background |
| **Recent calls are empty** | On the phone: **EcoLink > Settings > Calls > Recent calls** |
| **No text messages** | On the phone: **EcoLink > Settings > Text messages on your devices**. If the switch is grey, see the [tip for Android](INSTALL.md#android) |
| **Something is missing for one device** | It may be turned off under **Settings > Features**, here or there |
| **The picture stutters** | Go nearer to the router, or use its 5 GHz network. Over Bluetooth there are no live pictures |
| **A large file waits** | Files over 20 MB wait for Wi-Fi |
| **Android does not ask for a permission any more** | It stops after two refusals. Open the permissions in the app info of EcoLink |

Nothing helps? [Open an issue](https://github.com/Koushik-16/Ecolink/issues) and describe what you did and what happened. Please leave
out names, numbers and codes. What cannot work at all is listed under [Limitations](LIMITATIONS.md).

## A lost or sold device

Remove it on **every other device**: open it, then **Remove device**. It can no longer connect, even if somebody unlocks it. Before
you sell a device, uninstall EcoLink on it; that deletes its keys.
