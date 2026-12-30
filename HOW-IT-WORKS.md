# How it works

Two small apps that talk to each other directly. There is no server in between.

- **PC app** (`windows/`): one C# program next to the clock. It listens on one TCP port, puts what arrives on the clipboard, and keeps a waiting list for the phone.
- **Phone app** (`android/`): Kotlin, plain Android, no libraries. It appears in the share menu, sends, and collects what is waiting.

**The phone always makes the connection.** That way it works on mobile data and through a VPN, and the phone needs no open port.

## What happens when you share something

1. The phone connects to the PC's address. If that fails and you've set it up, it turns on your VPN and tries again.
2. Both sides encrypt the connection and prove that they know the pairing code.
3. The phone sends the files. The PC saves them and puts them on the clipboard.
4. While it's connected, the phone also collects anything the PC has waiting for it.
5. If the phone turned the VPN on, it turns it off again.

## What happens when you send something to the phone

The PC only puts it on a list. The phone collects it when you open the app (it shows what arrived at the top), tap **Get from PC**, send something, or straight away if **Receive automatically** is on. In that last case the phone keeps one quiet connection open, and the PC answers as soon as the list changes. Neither side checks on a timer.

An item leaves the list only after the phone has said that it's saved. Every item has a random ID, so a dropped connection neither loses it nor delivers it twice. The PC window keeps showing the last 20 delivered items under their own heading, until PasteBounce closes. They aren't sent again.

**Nothing is ever replaced.** If a file with the same name is already there, the new one gets a number: `photo (2).jpg` on the PC, `photo (1).jpg` on the phone. Android stops counting after about 30, so from then on the phone puts the time in the name. If something doesn't fit on the phone, it stays on the PC's list and the rest still arrives.

## Updates

The PC app looks for a new version once a day, or as often as you choose. It sets one alarm for the next look and does nothing until then. The look itself happens in a second process that ends within a moment, so it leaves nothing behind in memory.

1. It downloads `update.txt` from the latest release on GitHub: the version, the SHA-256 of the program, and a signature over both.
2. The signature has to be made with the key that also signs the phone app. The public half is part of the program ([`Updates.cs`](windows/src/Updates.cs)). Someone who could replace the files in a release still couldn't make PCs install them.
3. If the version is newer, it downloads the program and compares the SHA-256.
4. When the window is closed, nothing is being transferred and no text is waiting, it starts the new version. That one closes the old one, takes its place and carries on.

Every release has to pass a real update first: an older version is installed on a clean Windows machine and has to replace itself, and a paired phone has to get in again without a new code ([`try-update.mjs`](.github/try-update.mjs)).

An older version is never installed, not even with a valid signature. The phone app never looks for updates by itself: Google Play does that, or you do.

## Different versions

The PC and the phone are updated on different days, so the first thing the two apps tell each other is the newest and the oldest version of the format they speak. They then use the newest one that both know.

- **One app is older:** everything it knows keeps working.
- **You ask for something the PC app doesn't know yet:** the phone says that the PC app needs an update.
- **There is no version in common:** nothing is transferred, and the phone says which app to update, with a button if it's the phone. This is also how a version with a security problem can be locked out: the PC app updates itself and then turns away phones that are too old.

Every change is tried with the last release and the oldest one that is still supported, in both directions, before it can be merged.

## Security

**The goal:** only your own paired phones can send to or collect from your PC, and nobody on the network can read or change anything, even on public Wi-Fi.

- **Encryption:** TLS 1.2 or 1.3, always. There is no unencrypted mode.
- **The PC's certificate** is made on the PC the first time it runs. Its private key stays in the Windows key store and can't be exported.
- **The pairing code** has 16 random characters (79 bits). You type it into the phone once. It never crosses the network.
- **Why nobody can sit in the middle:** no authority vouches for the PC's certificate, so the certificate alone proves nothing. Both sides therefore prove that they know the code with an HMAC-SHA256 that also covers the certificate's fingerprint. Someone in the middle has to use a different certificate, so the proofs don't match and both sides hang up before any file is sent.
- **The phone can't browse your PC.** It can only ask for items on the list, by their random ID. No request contains a path.
- **File names from the network** are cleaned on both sides, so they can't choose a folder or hide what kind of file it is. Received files are never opened by themselves.
- **Clipboard text** waiting for the phone stays in memory and is never written to a file or the log. The same goes for text you write on the phone. The phone app looks at the phone's clipboard only when you tap **Text or clipboard**, and doesn't show what another app has marked as sensitive, such as a password.
- **The firewall rule** lets in this one program, on the port you chose, from home and VPN addresses only. Nothing listens until you have chosen.

**What it doesn't protect against:** someone who already controls your unlocked PC or phone, or who has seen your pairing code. In that case, click **New code** on the PC. Every phone then has to be paired again.

## The wire format

It is described at the top of [`Protocol.cs`](windows/src/Protocol.cs). [`PcClient.kt`](android/app/src/main/java/com/metergames/pastebounce/PcClient.kt) is the phone's half. [`ProtocolHarness.kt`](tests/ProtocolHarness.kt) runs that same phone code against the real PC app. It also checks that a swapped certificate is refused, and that nothing readable shows up in the captured traffic.

## Where things are

| Phone app | |
|---|---|
| `ShareActivity`, `TransferActivity` | The small window that shows progress |
| `TextActivity` | The small window for text you copied or want to write |
| `TransferService` | Does the actual sending and collecting |
| `ReceiveService` | The quiet connection for "Receive automatically" |
| `Connector`, `VpnControl` | Reaching the PC, with or without the VPN |
| `Collector`, `Arrivals` | Saving what arrives, and telling you about it |

| PC app | |
|---|---|
| `TrayApp` | The icon next to the clock, and everything that needs the clipboard |
| `Server`, `Protocol`, `Identity` | Connections, wire format, certificate |
| `Outbox` | The waiting list |
| `MainWindow` | The window with its three pages |
| `Install` | Installing, starting with Windows, firewall, removing |
| `Updates` | Looking for a new version and checking its signature |

## Automatic VPN

PasteBounce can turn on a profile in [OpenVPN for Android](https://github.com/schwabe/ics-openvpn) through the interface that app offers to others. It only does that after you tap something, only when the PC can't be reached without it, and it leaves a VPN that was already on alone. Android allows one VPN at a time. If another one is on and the PC can't be reached through it, PasteBounce asks before switching.
