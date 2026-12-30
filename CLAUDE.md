# PasteBounce: project notes for Claude Code

Share something on an Android phone, press Ctrl+V on a Windows PC. It also works the other way: the PC keeps a waiting list and the phone collects from it. Two small apps, no cloud, no account.
The name is written **PasteBounce** wherever people see it, and `pastebounce` in the repo name, application ID and file names. The application ID (`com.metergames.pastebounce`) can never change.

- `windows/`: C# WinForms tray app, .NET Framework 4.8, one small exe, no dependencies. Built into Windows 11, so users install nothing.
- `android/`: Kotlin, plain Android views, no libraries. minSdk 29, targetSdk as required by Google Play.
- `tests/ProtocolHarness.kt`: runs the phone's real network code against the real PC app. It's the Gradle module `:transfer-test`.
- `android/app/src/androidTest/`: runs the phone app on an emulator with a stand-in PC (`StandInPc.kt`), because GitHub's emulator machines run Linux.
- The wire format is documented at the top of `windows/src/Protocol.cs`. `PcClient.kt` is the other half, and `StandInPc.kt` speaks it too. Released versions have to keep working: follow "Keep older versions working" in `CONTRIBUTING.md`.
- `icon/icon.svg` is the only drawing of the icon. `node icon/export.mjs` makes every size and the banners from it.
- `docs/`: the website, served by GitHub Pages. `play/`: texts and pictures for Google Play.
- `HOW-IT-WORKS.md` explains the design. Keep it and `docs/privacy.html` true when the code changes.

## Rules

- Free and open source: no ads, purchases, tracking or accounts.
- Once the repo is public, every change goes through a pull request. Only Ryan merges to `main`.
- **Every transfer must be encrypted.** No public release without it, no setting to turn it off, no unencrypted fallback.
- Keep it small. Avoid new dependencies, permissions and background services. If one is really needed, write down why.
- Idle CPU use on the PC must stay at practically zero: block on the socket, never poll.
- The phone always connects to the PC, never the reverse. The phone can only collect items from the waiting list, never ask for a path.
- Only a tap by the user may turn on the VPN.
- The PC app only installs updates signed with the release key (`windows/src/Updates.cs`, `.github/sign-update.sh`). Never add a way around that. If the key ever changes, old copies can't update any more.
- The phone app never updates itself or looks for updates: Google Play forbids it.
- People update their PC and their phone on different days. Never change an existing request, stored setting or `update.txt`; add to them. Only Ryan decides to raise `Oldest`/`OLDEST` (label `drops-old-versions`).
- Received files are never opened or run automatically. File names from the network always go through `CleanName`.
- One image goes on the clipboard only as an image, not also as a file, because some apps would paste it twice.
- Never commit a keystore, password or pairing code. Never print them either.
- `android/**/de/blinkt/openvpn/api/` comes from OpenVPN for Android's remote-control example (Apache 2.0). Keep its package name, headers and licence file. Don't copy anything else from that repo: the rest is GPL.
- UI text is short, plain and says what to do next.

## Build

- PC: `dotnet build windows -c Release`
- Phone: `cd android`, then `gradlew.bat assembleDebug`
- Try the PC app without touching the installed one: set `PASTEBOUNCE_CONFIG` to an empty folder first. The exe is locked while it runs; `--quit` closes it.

## Check before every pull request

- PC style: `dotnet format windows --verify-no-changes`
- Transfer test (Windows, replaces the clipboard): `gradlew.bat :transfer-test:run`
- Phone: `gradlew.bat ktlint testDebugUnitTest lintDebug`, and `connectedDebugAndroidTest` with an emulator running. Set `ANDROID_SERIAL` to that emulator first: the test runs on every connected device, clears the app's settings and removes the app
- Look at the screens after changing them, in dark mode and with large text as well.
- Release builds of the phone app are shrunk, which renames classes. Never take a name that another app sees from a class name, and try VPN changes with a release build too.

## Release

Add a section to `CHANGELOG.md`, then push a tag like `v1.2.3`. The workflow builds and signs both apps, lets an older PC app update itself to the new one (`.github/try-update.mjs`), and prepares a draft. Both versions come from the tag. Ryan publishes it. If a version adds something that needs both apps, or raises `Oldest`, it goes to Google Play first and to GitHub once it can be installed there, because PCs update themselves within a day. The file names never change, because the website links to them and the PC app updates from them. Google signs the Google Play copy with its own key, so it can't update a copy from GitHub, or the other way round.
