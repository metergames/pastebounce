<p align="center"><img src="docs/icon.png" width="96" alt=""></p>
<h1 align="center">PasteBounce</h1>
<p align="center"><b>Share something on your Android phone, then press Ctrl+V on your Windows PC.</b><br>Files, pictures and text also go the other way. No cloud, no account, always encrypted.</p>
<p align="center"><img src="docs/demo.gif" width="720" alt="A photo is shared to PasteBounce on a phone, then pasted into a message on a PC with Ctrl+V"></p>

## Download

You need both. They're free, and tiny.

| [PasteBounce for Windows](https://github.com/metergames/pastebounce/releases/latest/download/pastebounce-windows.exe) | [PasteBounce for Android](https://github.com/metergames/pastebounce/releases/latest/download/pastebounce-android.apk) |
|---|---|
| 0.2 MB, for Windows 11 and up-to-date Windows 10 | 0.1 MB, for Android 10 and newer |

**Windows will warn you the first time.** The program isn't signed, because a certificate costs money every year, so Windows says it doesn't know it. Click **More info**, then **Run anyway**. If you'd rather not take my word for it, compare your download with `SHA256SUMS.txt` in the [release](https://github.com/metergames/pastebounce/releases/latest), or [build it yourself](CONTRIBUTING.md).

## Set it up

1. **PC:** open `pastebounce-windows.exe`. Choose a port and a connection, or keep what's there, and click **Continue**. Windows asks for permission once: click **Yes**. PasteBounce then waits next to the clock, behind the little **^**.
2. **Phone:** install the APK. Android asks you once to allow installing apps from your browser.
3. **Connect them:** on the phone, type in the address and code that the PC shows under **Phone setup**. Your phone has to be on the same network as your PC.

<img src="docs/setup.png" width="720" alt="The Phone setup page on the PC shows an address, a port and a pairing code. The phone has fields for the same three things.">

## Use it

**Phone to PC:** tap **Share** in any app, choose **PasteBounce**, and press Ctrl+V on your PC. One picture pastes as a picture. Several files paste as files. Files are also kept in `Downloads\PasteBounce`.

**PC to phone:** right-click files and choose **Send to > Phone**, or drop them on the PasteBounce window. **Send clipboard** sends the text or picture you just copied. Your phone collects it all when you open the app or tap **Get from PC**, which you can add to Quick Settings. With **Receive automatically** on, things arrive by themselves.

<img src="docs/to-phone.png" width="720" alt="Three files wait in the PasteBounce window on the PC. The phone shows that three items arrived.">

## Away from home

PasteBounce works wherever your phone can reach your PC. Away from home, that takes a VPN to your home network. Many routers have one built in.

**With OpenVPN**, PasteBounce can do that part for you: install [OpenVPN for Android](https://play.google.com/store/apps/details?id=de.blinkt.openvpn), add your profile there, and turn on **Turn on the VPN when needed** in PasteBounce. It turns the VPN on for a transfer and off again afterwards. If your PC can be reached without it, or your VPN is already on, it leaves things as they are.

**With another VPN**, such as WireGuard or Tailscale, turn it on yourself and share as usual.

- If your VPN has its own firewall, let the phone reach your PC on the **TCP port** you chose (45820, unless you changed it). That covers both directions.
- **Don't open the port to the internet** on your router. The VPN is what lets you in.
- Your PC has to be on and awake.
- Give your PC a fixed address in your router (often called *DHCP reservation*), so the phone keeps finding it.

**A VPN on your PC**, such as Proton VPN, can stay on. If the phone can't get through then, allow local network connections in that VPN's settings.

## Settings on the PC

| Setting | What it does |
|---|---|
| Save files in | Where files from your phone go |
| Connection | **Automatic** listens on every connection. Pick one to accept phones only through that one. |
| Send clipboard with | A keyboard shortcut that sends whatever you copied to your phone |
| Copy what arrives | Turn it off to only save files and leave your clipboard alone |
| Start with Windows | On from the start |
| Updates | See your version, click **Check now**, and choose how often PasteBounce looks for a new one: every 6 or 12 hours, every day, every week, or never by itself. New versions install themselves when you're not using PasteBounce, or only when you say so. |

**On your phone,** Google Play updates the app if you got it there. Otherwise, tap the version at the bottom of the app to see the newest one.

To uninstall it, use **Installed apps** in Windows, or **Remove from this PC** in the settings.

## Private and secure

- Your files go straight from one device to the other. There's no server, no account, no ads and no tracking.
- The PC app asks GitHub once a day if there's a new version, and only installs one that carries this project's signature. You can turn that off. The phone app only ever talks to your PC.
- Every transfer is encrypted, and only phones that know your pairing code get in.
- Your phone can only collect what you put on the list. It can't look around on your PC.
- Nothing that arrives is ever opened by itself.
- While it waits, the PC app uses practically no processor time.

[How it works](HOW-IT-WORKS.md) has the details, and here is the [privacy policy](https://metergames.github.io/pastebounce/privacy.html). Found a security problem? [Please report it privately.](SECURITY.md)

## Is something else a better fit?

PasteBounce does one thing: share, then Ctrl+V, between Android and Windows. These are good at other things:

| | Choose it if you want |
|---|---|
| [LocalSend](https://github.com/localsend/localsend) | To send files between almost any devices on the same network, including iPhones, Macs and Linux |
| [KDE Connect](https://kdeconnect.kde.org) | Your phone and PC tied together: notifications, remote control, files and more |
| [PairDrop](https://github.com/schlagmichdoch/PairDrop) | To send files from any browser, without installing anything |
| [ClipShare](https://github.com/thevindu-w/clip_share_client) | The closest to PasteBounce, and it also works with Linux and macOS. Encryption is optional there, with certificates you make yourself. |
| [Sefirah](https://github.com/shrimqy/Sefirah) | Clipboard, notifications, texts and your phone's storage on your Windows PC |
| [PasteFerry](https://github.com/baiyuze/pasteferry) | A clipboard that syncs between computers by itself, with a history |
| [Link to Windows](https://support.microsoft.com/en-us/help/4551890/supported-devices-for-your-phone-experiences) | What Windows already has: calls, messages and notifications. It needs a Microsoft account, and copying between devices only works with certain phones. |

*Checked in December 2026. If something has changed, please [tell me](https://github.com/metergames/pastebounce/issues).*

## If it doesn't work

- **The phone can't reach the PC:** check that both are on the same network, not a guest Wi-Fi, and that the address is still the one under **Phone setup**. Then check that you clicked **Yes** when Windows asked about the firewall. Other security programs can have a firewall of their own.
- **It worked yesterday:** your router probably gave the PC a new address. A fixed address prevents that.
- **Receive automatically stops after a while:** some phones close apps to save power. Set PasteBounce's battery use to **Unrestricted** in Android's settings.

Still stuck? [Open an issue.](https://github.com/metergames/pastebounce/issues/new/choose)

## Build it or help out

The PC app is C#, the phone app is Kotlin, and neither needs extra libraries. [CONTRIBUTING.md](CONTRIBUTING.md) has the commands. There are a few [good first issues](https://github.com/metergames/pastebounce/issues?q=is%3Aopen+label%3A%22good+first+issue%22) if you'd like to start small.

## Licence

[MIT](LICENSE). The parts by others are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Android, Windows and OpenVPN are trademarks of their owners, who have nothing to do with this project.
