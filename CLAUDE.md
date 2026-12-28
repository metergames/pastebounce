# PasteBounce: project notes for Claude Code

Share something on an Android phone, press Ctrl+V on a Windows PC. It also works the other way: the PC keeps a waiting list and the phone collects from it. Two small apps, no cloud, no account.
The name is written **PasteBounce** wherever people see it, and `pastebounce` in the repo name, application ID and file names. The application ID (`com.metergames.pastebounce`) can never change.

- `windows/`: C# WinForms tray app, .NET Framework 4.8, one small exe, no dependencies. Built into Windows 11, so users install nothing.
- `android/`: Kotlin, plain Android views, no libraries. minSdk 29, targetSdk as required by Google Play.
- `tests/ProtocolHarness.kt`: runs the phone's real network code against the running PC app.
- The wire format is documented at the top of `windows/src/Protocol.cs`. `PcClient.kt` is the other half: change both together and bump the version byte.

## Rules

- Free and open source: no ads, purchases, tracking or accounts.
- Once the repo is public, every change goes through a pull request. Only Ryan merges to `main`.
- **Every transfer must be encrypted.** No public release without it, no setting to turn it off, no unencrypted fallback.
- Keep it small. Avoid new dependencies, permissions and background services. If one is really needed, write down why.
- Idle CPU use on the PC must stay at practically zero: block on the socket, never poll.
- The phone always connects to the PC, never the reverse. The phone can only collect items from the waiting list, never ask for a path.
- Only a tap by the user may turn on the VPN.
- Received files are never opened or run automatically. File names from the network always go through `CleanName`.
- One image goes on the clipboard only as an image, not also as a file, because some apps would paste it twice.
- Never commit a keystore, password or pairing code. Never print them either.
- `android/**/de/blinkt/openvpn/api/` comes from OpenVPN for Android's remote-control example (Apache 2.0). Keep its package name, headers and licence file. Don't copy anything else from that repo: the rest is GPL.
- UI text is short, plain and says what to do next.

## Build

- PC: `dotnet build windows -c Release`
- Phone: `cd android`, then `gradlew.bat assembleDebug` (create the wrapper first)
