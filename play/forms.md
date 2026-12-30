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
| App signing | Google's key, which it makes by itself. The project's release key only signs what we upload. So a phone can't switch between the GitHub and Google Play copies without uninstalling the app first. |
| Automatic protection | Installer check off. It adds Google's code to the app and sends people who got it from GitHub to Google Play. |

## App content

| Form | Answer |
|---|---|
| Privacy policy | `https://metergames.github.io/pastebounce/privacy.html` |
| Ads | No ads |
| Sign-in details | Yes, restricted, because Google counts "actions to be carried out on another device". No account is needed. Add the text from [review-notes.md](review-notes.md). |
| Content rating | A person has to fill this in: the [rating organisation's terms](https://web.iarcservices.com/terms) don't allow automatic programs. Category "All other app types". No to every question about violence, sexuality, language, controlled substances and gambling. Users can't meet or message other people: they only send to their own devices. Doesn't share their location. No purchases. |
| Target audience | 18 and over only. The app isn't made for children, and this avoids the extra rules for them. |
| News app | No |
| Government app | No |
| Financial features | None |
| Health | None |
| Advertising ID | Not used |
| AI asset declaration (store listing) | Don't label assets |
| Trader status | Doesn't apply to this app: it's free and earns nothing |

## Data safety

**Does the app collect or share any of the required user data types? No.**

Why this is true:

- The developer has no server and receives nothing.
- Files and text go from the user's phone to the user's own PC, encrypted between the two. Google doesn't count data as collected if nobody but the sender and the recipient can read it.
- There are no analytics, ads, crash reports or other companies' code that sends anything.

If the form still asks about security: data is encrypted in transit, yes.

## Foreground services

Two are declared. The form only asks for the use and a link to a video for each. The videos are on the website, so they have to stay in `docs/` under these names. The answers below are for questions from Google.

### Data sync (`FOREGROUND_SERVICE_DATA_SYNC`)

- **Use:** Network processing: Other
- **What it does:** The user shares or picks files to send to their own PC, or taps Get from PC to download what they prepared there. The service runs only during that transfer. It shows the progress and stops by itself at the end.
- **If the system delays it:** The user has just tapped and is waiting to paste on the PC. A delay would look like a failure.
- **If the system interrupts it:** The file arrives incomplete, and the user has to share it again.
- **Video:** https://metergames.github.io/pastebounce/video-send.mp4. A photo is shared to PasteBounce, the progress is shown, and the app confirms that it can be pasted on the PC.

### Connected device (`FOREGROUND_SERVICE_CONNECTED_DEVICE`)

- **Use:** Continuous data transfer to an external device
- **What it does:** If the user turns on Receive automatically, the phone keeps one connection open to the PC they paired in the app, over the local network or a VPN. What they send from the PC then arrives right away. It's off until the user turns it on, a notification is visible the whole time, and it has a button to turn it off.
- **If the system delays it:** Things sent from the PC don't arrive until the user opens the app, which is exactly what this feature is meant to avoid.
- **If the system interrupts it:** The connection to the PC is lost, and nothing arrives any more.
- **Video:** https://metergames.github.io/pastebounce/video-receive.mp4. The user enters the PC's address and pairing code in the app, connects, turns on Receive automatically, and a picture sent from the PC arrives.
