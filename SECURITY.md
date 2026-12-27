# Security

[← Overview](README.md) · [How to use](docs/USER-GUIDE.md) · [Privacy](PRIVACY.md) · [Security](SECURITY.md)

<img src="docs/images/private.svg" width="100%" alt="Data goes only from one of your devices to another, encrypted from end to end">

*EcoLink 0.3 for Android, Windows and Linux. Last changed: 27 December 2026.*

**In short:** only devices that you have paired can connect. Everything between them is encrypted with TLS 1.3 and a post-quantum key
exchange, also when another of your devices passes it on. What a device may do is decided on the device it happens to.

| Question | Answer |
| --- | --- |
| Can somebody in my Wi-Fi read what I send? | No. They can see that devices use EcoLink, but not what they send |
| Can somebody in my Wi-Fi connect? | Not without a pairing code that you show them |
| Can the developer see my data? | No. There is no server |
| What if I lose a device? | [Remove it](docs/USER-GUIDE.md#a-lost-or-sold-device) on your other devices |
| Has it been audited? | **Not by independent experts.** The developers have reviewed it and test it automatically |

## How EcoLink protects you

**Identity.** Each device makes its own Ed25519 and X25519 keys. The private keys never leave it. A device is
recognised by its key, not by its name or address.

**Pairing.** The QR code contains the public key, the local addresses and a random 128-bit secret. The scanning device
accepts only that key, and proves with a keyed BLAKE3 hash, bound to this one TLS connection, that it has seen the
code. A code works once, ends after 2 minutes, and is closed after 5 wrong attempts. The window with the code is left out of
screenshots and recordings on Android and Windows.

**Connection.** Everything runs in QUIC with TLS 1.3, encrypted with AES-256-GCM. Both sides prove their identity with raw public keys (RFC 7250);
there is no certificate authority that could be deceived. Unknown devices are refused before they can send anything
but a pairing attempt. Until a device has proved who it is, it gets room for a short greeting only, and one address cannot use up
the places of the others. A device that was only found by name must be in a private network.

**Post-quantum key exchange.** Every connection, by Wi-Fi or Bluetooth, agrees on its keys with X25519MLKEM768: X25519
together with ML-KEM-768 (FIPS 203). An attacker has to break both. So somebody who records your connections today
cannot read them later with a quantum computer. There is no fallback: a device that offers only the older method is
refused.

**Bluetooth.** Without Wi-Fi the same encrypted sessions run through Bluetooth. EcoLink does not rely on Bluetooth's own
encryption.

**Files.** Each one is checked with BLAKE3 when it arrives. Unfinished files stay in a hidden folder. Names from another device
cannot lead out of the receiving folder, imitate a device name of Windows, or hide their real ending with characters that turn the
direction of the text. A PC does not start a program from another device with one click. Windows also marks received files like
downloads from the internet, so SmartScreen checks programs and Office opens documents in its protected view.

**Shared folders.** Other devices see only the folders that you share. Links that lead elsewhere, hidden files, and everything in hidden
folders stay invisible, and an error message never tells the other device where the folder is.

**Damaged or hostile data.** A paired device could be broken or under somebody else's control. Sizes, lists, times and pictures from
other devices have limits, and a message that cannot be handled is left out instead of ending the app.

**Introductions.** Only your own PCs may introduce your devices to each other. They pass on public keys and local addresses only.
That includes further PCs: once you have paired a new PC with one of yours, that one introduces it to your other devices. So a PC that
somebody else controls could add a device; check the list if you remove one. You can turn introductions off on each PC.

**Features you do not use.** Each of them can be turned off on every device. The device then neither offers nor accepts it.

**Control of the PC.** Mouse, keyboard and commands of the PC are off for every device until the user of the PC allows
that device on the PC's own screen. A device can only start commands that were set up on the PC; it sends the number of
one of them, never a command line.

**Wake-up calls.** The Bluetooth signal contains a keyed hash that changes every minute. Others can neither recognise nor
reuse it for long. Its key needs a random 256-bit secret that the two devices have exchanged inside a session.

**Storage.** Keys and personal data are in encrypted databases. The key for it is protected by the Android Keystore, or by the TPM or your
account on Windows. On Linux it is a file that only your user can read. See [what is stored, and how](PRIVACY.md#what-is-stored-on-the-android-device).

## Security rules

For users:

1. Pair only your own devices, and never show a pairing code to others or in a screen recording.
2. Every paired device can use what you have allowed on this one. Remove a lost device at once, on every other device.
3. Download EcoLink only from this repository, and compare the checksums.
4. Allow remote control (accessibility), control of the PC and deleting from other devices only if you need them. A device
   that may use the keyboard of the PC can do there whatever you can do.

For everybody who works on the code:

1. Never commit keys, passwords, `keystore.properties`, certificates, logs, or personal data, also not in tests.
2. Never write contents, names, numbers or keys to a log.
3. No server, no analytics and no new network address without changing [PRIVACY.md](PRIVACY.md) first.
4. Treat everything from another device as untrusted: check lengths, names and paths in the core.
5. Do not invent cryptography. Protocol field numbers, close codes and hash labels never change their meaning.
6. New abilities are off until the user allows them, and are visible while they run.
7. The tests of the core and of all apps must pass before a release.

## Known limits

- EcoLink has **not been audited** by independent experts.
- The local network can see *that* devices use EcoLink and their addresses, but not what they send.
- Devices prove who they are with Ed25519 signatures, which a large quantum computer could forge. It would have to exist
  and take part *while* devices connect; it does not help against connections recorded earlier. ML-KEM cannot
  replace signatures.
- The ML-KEM code (the Rust crate `ml-kem`) has never been audited independently. Because X25519 is always used as well,
  an error in it alone does not make a connection weaker than without it.
- On Windows the key of the database is wrapped by an RSA key in the TPM, which is not post-quantum. Somebody would need
  your files *and* a large quantum computer. TPMs do not offer ML-KEM to Windows apps yet.
- On Linux, a program that runs as your user can read the key of the database, as it can read your other files. A keyring would be locked
  when EcoLink starts with your session, and many desktops have none.
- The programs for Windows and the packages for Linux are not signed with a certificate. Compare the checksums.
- A device that is already under somebody else's control can use whatever its links allow.
- Android protects the settings of the app, such as notes about callers, only by its private storage and the encryption
  of the device; they are not encrypted a second time.

## Supported versions

Only the newest version gets fixes.

## Reporting a problem

Please do not describe a weakness in a public issue. Use **Security → Report a vulnerability** in this repository if it
is offered; otherwise open an issue that only asks for a private contact. Describe the version, the steps and the effect.
This is a private project without guaranteed response times.
