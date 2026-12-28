# Limitations

[← Overview](../README.md) · [How to use](USER-GUIDE.md) · [Features](FEATURES.md) · **Limitations**

## In general

- Versions from 0.2.0 on do not connect to 0.1.0, because they accept only the post-quantum key exchange. Update every device.
- Up to 15 devices per group, PCs included. More are not refused, but not tested.
- Several PCs need version 0.3.0 on each PC. A PC with 0.2 refuses a second one, and phones and tablets with 0.2
  do not learn about it.
- The screen of a PC cannot be seen on other devices yet, also not on another PC.
- Bluetooth allows one device at most seven active connections. Without a common network, a large group is therefore not
  complete.
- Everything happens in the local network or over Bluetooth. There is no connection over the internet.
- Networks that separate their devices, such as guest or hotel Wi-Fi, allow no connection.
  Some phones also separate the guests of their hotspot from each other. EcoLink then connects them through the device
  with the hotspot.
- Two networks need a device that is in both. A PC can stay on the Wi-Fi while its own hotspot is on. Many phones turn
  their Wi-Fi off for the hotspot; then only a device that is paired in the Bluetooth settings can bridge the gap, with the
  limits of Bluetooth. At most two devices pass a connection on, and at most one step is Bluetooth.
- Passing a connection on needs version 0.2.1 on all devices involved, and uses some battery on the one in between.
- A device that is switched off cannot be reached. Neither can an app that was force-stopped in the Android settings.
- Some brands stop apps when the screen is off. EcoLink then needs the exception from battery optimisation, and
  sometimes a further switch of the brand. **Stay connected when locked** uses more battery.
- There is no version for iPhone, iPad or Mac.

## Calls

- **Calls cannot be recorded.** Android gives apps silence instead of the sound of a call
  ([Android documentation](https://developer.android.com/media/platform/sharing-audio-input)). Only the phone app of the
  maker can do it. EcoLink shows *its* recordings on your other devices, if the maker saves them as files.
- **On Windows and other Android devices, the voice stays on the phone.** Android gives the sound of a mobile call to no app, and
  Windows refuses its Bluetooth call interface to EcoLink. A driver of our own would not change it. If you answer on such a device and
  EcoLink is the phone app, the phone turns on its loudspeaker, so that you can talk near it; or transfer the call to a headset.
- A **Linux PC** can be speaker and microphone of a call: pair the phone in the Bluetooth settings, and choose the PC under **Transfer
  call**. It needs PipeWire or PulseAudio with the hands-free profile. *Written, but not yet tried with a real phone.*
- Your other devices show recent calls only after you allow them on the phone: **Settings > Calls > Recent calls**.
- Blocking, silencing unknown callers and answering with a message need EcoLink to be the phone app.
- Not possible for an app like this: spam lists of Google or the network operator, Google's Call Screen, live transcripts,
  Wi-Fi calling and VoLTE settings.

## Messages

- Text messages need the edition from this page, because Google Play does not allow them for an app like this.
- No RCS chats. Pictures in messages (MMS) are shown, but cannot be sent.

## Screens, sound and headphones

- Android asks before every sharing of the screen. This cannot be skipped.
- Protected content, such as many films and banking apps, stays black.
- Some apps forbid that their sound is shared.
- Android lets no app connect or disconnect Bluetooth headphones. On Android, EcoLink sends the *sound* to the device
  that has the headphones, or opens the Bluetooth settings.
- Some phones, for example the vivo T2 Pro 5G, ignore it when an app changes their volume. There, silence the phone with its own keys while
  another device plays its sound, and do not expect the volume control of your other devices to work.
- No live pictures over Bluetooth, and files over 20 MB wait for Wi-Fi. Live sound over Bluetooth is compressed and comes about half a second
  late.
- Sound over Wi-Fi arrives a little later than it is played. For videos that run on the phone, use the PC as a Bluetooth speaker: the
  phone then keeps picture and sound together. Phones and tablets cannot be such speakers, because Android does not allow it. They do play
  the sound of your other EcoLink devices, over Wi-Fi or over EcoLink's own Bluetooth connection.
- High resolution needs an output with 96 kHz in the sound settings of the sending PC. Most phones send at 48 kHz, and at
  96 kHz only if the phone itself mixes its sound at that rate. This has not been measured on phones yet.
- A camera shows only the controls that it has. On Linux, zoom, brightness and white balance are calculated by EcoLink, and photos have
  the size of the video.
- The microphone and other sound of a device stop while a phone call runs, so that nobody hears their own voice.
- Mouse and keyboard control of an Android device needs the edition from this page and its accessibility permission.

## Control of the PC

- Windows does not let EcoLink control windows that run as administrator, the sign-in screen or the question for
  administrator rights.
- Restarting and shutting down do not force programs to close.
- Choosing the sound output uses an interface that Windows does not document. An update of Windows could break it.
- The PC cannot be unlocked from the phone, and an Android device cannot become an extra monitor: Windows allows that only
  to signed drivers.

## Files

- On Android other devices see photos, videos, music and folders that you have chosen, not the whole storage.
- Copies of synchronised folders are always in `Downloads/EcoLink`.
- Files of a device in Windows Explorer can only be read: changing or deleting them there does not change the device, and
  Windows refuses new files in that folder. Files that were not opened yet have no preview.
- Files are never converted. Whether a format can be opened depends on the device.

## Windows

- Windows 11 only. Tried on one build so far (26300). English only.
- **The version for ARM has never been started on a real device.** It is built and checked, but we had no such PC.
- The program is not signed, so Windows warns at the first start.
- In standby Windows cuts all connections. **Stay connected while this PC is locked** keeps a PC on mains power awake; it is
  off at first.
- The PC can release and connect Bluetooth headphones only if their driver offers it.

## Linux

- **Tried only on x64, inside WSL 2 on a Windows PC,** and not yet on a separate Linux PC. The version for ARM has never been started.
- Needs glibc 2.31 or later: Ubuntu 20.04, Debian 11, Fedora 32 or newer. Alpine Linux is not supported.
- No Bluetooth as a way to other devices, nor for ringing sleeping ones. A Linux PC needs a network. Being the Bluetooth speaker or headset
  of a phone works without EcoLink's own connection.
- Linux cannot leave out the sound of a single app: what a device plays on this PC is a part of what this PC sends to other devices.
- Sharing the camera needs `ffmpeg` with H.264. Fedora's own ffmpeg can be too small; the one of RPM Fusion works.
- Not in the Linux app: showing notifications of the PC on other devices, files of a phone in the file manager, moving headphones.
- Mouse and keyboard from another device need a desktop with the RemoteDesktop portal, such as GNOME or KDE Plasma. The desktop asks
  you once itself.
- Some desktops, such as GNOME without an extension, show no icon in the panel. Start EcoLink again to get its window back.
- The key of the database is a file that only your user can read; there is no TPM behind it.
- English only.
