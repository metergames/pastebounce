# Contributing

Thanks for helping! Bug reports, ideas, fixes and better wording are all welcome.

For anything bigger than a small fix, please open an issue first, so you don't spend an evening on something that won't fit. PasteBounce is meant to stay small.

## Build it

You need [Git](https://git-scm.com). Then, depending on what you want to change:

| Part | You need | Build |
|---|---|---|
| PC app (`windows/`, C#) | Windows and the [.NET SDK](https://dotnet.microsoft.com/download), version 8 or newer | `dotnet build windows -c Release` |
| Phone app (`android/`, Kotlin) | [Android Studio](https://developer.android.com/studio), or JDK 17 and the Android SDK | `cd android`, then `gradlew assembleDebug` |

The PC app ends up in `windows/bin/Release/net48/PasteBounce.exe`, the phone app in `android/app/build/outputs/apk/debug/`. On Linux and Mac, write `./gradlew`.

**Try your PC app without touching the one you use:** set `PASTEBOUNCE_CONFIG` to an empty folder first. That copy keeps its settings there, doesn't install itself, and leaves the firewall and startup alone.

```powershell
$env:PASTEBOUNCE_CONFIG = "$env:TEMP\pastebounce-test"
.\windows\bin\Release\net48\PasteBounce.exe
```

An Android emulator reaches your PC at `10.0.2.2`.

## Test it

Every pull request is checked automatically in a few minutes. You can run the same checks yourself:

| Check | Command |
|---|---|
| Transfer test: the phone's network code against the real PC app, both directions, with encryption | On Windows, build the PC app, then in `android`: `gradlew :transfer-test:run` |
| Phone app on an emulator or phone | In `android`: `gradlew connectedDebugAndroidTest` |
| Unit tests | In `android`: `gradlew testDebugUnitTest` |
| Android Lint | In `android`: `gradlew lintDebug` |
| Style | `dotnet format windows`, and in `android`: `gradlew ktlintFormat` |

The transfer test replaces what is on your clipboard. The emulator test clears PasteBounce's settings on the device it runs on.

## A few rules

- **Everything that is sent stays encrypted.** No option to turn that off.
- No ads, tracking, accounts or cloud.
- Avoid new dependencies, permissions and background work. If one is really needed, say why in the pull request.
- While the PC app waits, it uses practically no processor time. Never check something on a timer.
- The phone connects to the PC, never the other way round. The phone can only collect what was put on the waiting list.
- Only a tap may turn on the VPN.
- If you change what goes over the network, change `windows/src/Protocol.cs`, `PcClient.kt` and `StandInPc.kt` together, and raise the version byte.
- Text in the apps is short, plain, and says what to do next.

[How it works](HOW-IT-WORKS.md) explains the design in a few minutes.

## Send it

Fork the repo, make a branch, and open a pull request against `main`. One change per pull request is easiest to review. By contributing, you agree that your work is published under the [MIT License](LICENSE).
