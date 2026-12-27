# Security

## How EcoLink protects you

**Identity.** Each device makes its own Ed25519 and X25519 keys. The private keys never leave it. A device is
recognised by its key, not by its name or address.

**Pairing.** The QR code contains the public key, the local addresses and a random 128-bit secret. The scanning device
accepts only that key, and proves with a keyed BLAKE3 hash, bound to this one TLS connection, that it has seen the
code. A code works once, ends after 2 minutes, and is closed after 5 wrong attempts.

**Connection.** Everything runs in QUIC with TLS 1.3, encrypted with AES-256-GCM. Both sides prove their identity with raw public keys (RFC 7250);
there is no certificate authority that could be deceived. Unknown devices are refused before they can send anything
but a pairing attempt.

**Post-quantum key exchange.** Every connection, by Wi-Fi or Bluetooth, agrees on its keys with X25519MLKEM768: X25519
together with ML-KEM-768 (FIPS 203). An attacker has to break both. So somebody who records your connections today
cannot read them later with a quantum computer. There is no fallback: a device that offers only the older method is
refused.

**Bluetooth.** Without Wi-Fi the same encrypted sessions run through Bluetooth. EcoLink does not rely on Bluetooth's own
encryption.

**Files.** Each one is checked with BLAKE3 when it arrives. Unfinished files stay in a hidden folder, and names from
another device cannot lead out of the receiving folder.

**Introductions.** Only your own PC may introduce your Android devices to each other. It passes on public keys and local
addresses only, and can never introduce a second PC.

**Control of the PC.** Mouse, keyboard and commands of the PC are off for every device until the user of the PC allows
that device on the PC's own screen. A device can only start commands that were set up on the PC; it sends the number of
one of them, never a command line.

**Wake-up calls.** The Bluetooth signal contains a keyed hash that changes every minute. Others can neither recognise nor
reuse it for long. Its key needs a random 256-bit secret that the two devices have exchanged inside a session.

**Storage.** See [what is stored, and how](PRIVACY.md#what-is-stored-on-the-android-device).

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
7. The tests of the core and of both apps must pass before a release.

## Known limits

- EcoLink has **not been audited** by independent experts.
- The local network can see *that* devices use EcoLink and their addresses, but not what they send.
- Devices prove who they are with Ed25519 signatures, which a large quantum computer could forge. It would have to exist
  and take part *while* devices connect; it does not help against connections recorded earlier. ML-KEM cannot
  replace signatures.
- The ML-KEM code (the Rust crate `ml-kem`) has never been audited independently. Because X25519 is always used as well,
  an error in it alone does not make a connection weaker than without it.
- After updating from 0.1.0, wake-up calls are protected by X25519 alone until the two devices have connected once.
- On Windows the key of the database is wrapped by an RSA key in the TPM, which is not post-quantum. Somebody would need
  your files *and* a large quantum computer. TPMs do not offer ML-KEM to Windows apps yet.
- A device that is already under somebody else's control can use whatever its links allow.
- Android protects the settings of the app, such as notes about callers, only by its private storage and the encryption
  of the device; they are not encrypted a second time.

## Supported versions

Only the newest version gets fixes.

## Reporting a problem

Please do not describe a weakness in a public issue. Use **Security → Report a vulnerability** in this repository if it
is offered; otherwise open an issue that only asks for a private contact. Describe the version, the steps and the effect.
This is a private project without guaranteed response times.
