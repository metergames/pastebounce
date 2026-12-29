# Answers for the forms in Google Play Console

Based on what the code does on 2026-12-28. These are statements in the maintainer's name, so read them once more before submitting.

## Create the app

| Question | Answer |
|---|---|
| App name | PasteBounce: phone to PC |
| Default language | English (United States) |
| App or game | App |
| Free or paid | Free. This can't be changed to paid later. |
| Package name | `com.metergames.pastebounce` |
| App signing | **Use the project's own key**, not one made by Google. This is hard to undo. |

## App content

| Form | Answer |
|---|---|
| Privacy policy | `https://metergames.github.io/pastebounce/privacy.html` |
| Ads | No ads |
| App access | All of it is available without a login. Add the text from [review-notes.md](review-notes.md), because it needs the Windows app. |
| Content rating | Category "All other app types". No to every question about violence, sexuality, language, controlled substances and gambling. Users can't meet or message other people: they only send to their own devices. Doesn't share their location. No purchases. |
| Target audience | 18 and over only. The app isn't made for children, and this avoids the extra rules for them. |
| News app | No |
| Government app | No |
| Financial features | None |
| Health | None |
| Advertising ID | Not used |

## Data safety

**Does the app collect or share any of the required user data types? No.**

Why this is true:

- The developer has no server and receives nothing.
- Files and text go from the user's phone to the user's own PC, encrypted between the two. Google doesn't count data as collected if nobody but the sender and the recipient can read it.
- There are no analytics, ads, crash reports or other companies' code that sends anything.

If the form still asks about security: data is encrypted in transit, yes.

## Foreground services

Two are declared. Google wants a video for each: upload `video-send.mp4` and `video-receive.mp4` to YouTube as unlisted (they're too big for the repo), and paste the links.

### Data sync (`FOREGROUND_SERVICE_DATA_SYNC`)

- **Use:** Network transfer: Upload or download
- **What it does:** The user shares or picks files to send to their own PC, or taps Get from PC to download what they prepared there. The service runs only during that transfer. It shows the progress and stops by itself at the end.
- **If the system delays it:** The user has just tapped and is waiting to paste on the PC. A delay would look like a failure.
- **If the system interrupts it:** The file arrives incomplete, and the user has to share it again.
- **Video:** `video-send.mp4`. A photo is shared to PasteBounce, the progress is shown, and the app confirms that it can be pasted on the PC.

### Connected device (`FOREGROUND_SERVICE_CONNECTED_DEVICE`)

- **Use:** Continuous Data Transfer to an External Device
- **What it does:** If the user turns on Receive automatically, the phone keeps one connection open to the PC they paired in the app, over the local network or a VPN. What they send from the PC then arrives right away. It's off until the user turns it on, a notification is visible the whole time, and it has a button to turn it off.
- **If the system delays it:** Things sent from the PC don't arrive until the user opens the app, which is exactly what this feature is meant to avoid.
- **If the system interrupts it:** The connection to the PC is lost, and nothing arrives any more.
- **Video:** `video-receive.mp4`. The user connects to the PC in the app, turns on Receive automatically, and a picture sent from the PC arrives.
