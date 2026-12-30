# Contributing

Thanks for helping. Bug reports, ideas, fixes and better wording are all welcome.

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
| Works with older versions: this source together with released versions of the other app | On Windows, in Git Bash: `bash .github/try-older-versions.sh` |
| Phone app on an emulator or phone | In `android`: `gradlew connectedDebugAndroidTest` |
| Unit tests | In `android`: `gradlew testDebugUnitTest` |
| Android Lint | In `android`: `gradlew lintDebug` |
| Style | `dotnet format windows`, and in `android`: `gradlew ktlintFormat` |

The transfer test and the one with older versions replace what is on your clipboard. The test on an emulator or phone runs on every connected device, clears PasteBounce's settings there and removes the app. To use only one device, set `ANDROID_SERIAL` to its name from `adb devices`.

## A few rules

- **Everything that is sent stays encrypted.** No option to turn that off.
- No ads, tracking, accounts or cloud.
- Avoid new dependencies, permissions and background work. If one is really needed, say why in the pull request.
- While the PC app waits, it uses practically no processor time. Never check something on a timer.
- The phone connects to the PC, never the other way round. The phone can only collect what was put on the waiting list.
- Only a tap may turn on the VPN.
- A new version has to work with the ones people already have. See below.
- Text in the apps is short, plain, and says what to do next.

[How it works](HOW-IT-WORKS.md) explains the design in a few minutes.

## Keep older versions working

People update their PC and their phone on different days. The PC app often updates itself first, and Google Play can take days longer. So each app has to get along with older versions of the other one, and this is checked for every pull request.

**To add something to what the two apps say to each other:**

1. Never change what is already there. Add a new request with a new number, or send something extra only if the other app is new enough to know it.
2. Raise `Newest` in `windows/src/Protocol.cs` and `NEWEST` in `PcClient.kt` to one more than in the last release. If that has already happened since the last release, leave it.
3. Give the new request that version in `enum class Request` in `PcClient.kt`. If the PC app is older, the phone then says so by itself.
4. Describe it at the top of `Protocol.cs`, and teach it to `StandInPc.kt` if a phone test needs it.

**The same goes for what the apps store:** names in `settings.ini` and in `Prefs.kt` stay the way they are. Otherwise people would have to set up everything again.

**Leaving old versions behind** means raising `Oldest` and `OLDEST`. Everyone below that can't transfer anything until they update, so it's only for security problems, or when there is no other way. The check stays red until the maintainer adds the label `drops-old-versions` and runs it again.

## Send it

Fork the repo, make a branch, and open a pull request against `main`. One change per pull request is easiest to review. By contributing, you agree that your work is published under the [MIT License](LICENSE).
