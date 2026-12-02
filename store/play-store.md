# Google Play listing

Everything to paste into Play Console for Mac n Droid. The sections follow the order of Play Console's
menus. Text limits are noted next to each field.

---

## Main store listing (Grow users → Store presence → Main store listing)

**App name** (30 max)

```
Mac n Droid
```

**Short description** (80 max)

```
Your Android phone with your Mac or PC: notifications, texts, files and more
```

**Full description** (4000 max)

```
Mac n Droid connects your Android phone to your Mac, the way an iPhone works with a Mac. It works with Windows PCs and Linux (beta) too. Free, open source, and private: your phone and your computer talk directly over your own Wi-Fi, with no account, no cloud and no ads.

NOTIFICATIONS ON YOUR MAC OR PC
See your phone's notifications on your computer as they arrive: right in the MacBook notch on a Mac, or as regular notifications. Reply to messages and dismiss notifications without picking up your phone. Verification codes can be copied for you automatically.

TEXT MESSAGES
Read and reply to your text messages from your Mac or PC. Start new conversations and search your contacts.

CALLS
See who's calling on your computer and answer or decline from there.

CLIPBOARD
Copy on one device, paste on the other. The last 20 things you copied are kept on both, so you can copy them again. Passwords from password managers are never sent.

FILES, PHOTOS AND LINKS
Send files, photos and whole folders to your computer from the app, the share sheet or a Quick Settings tile. On a Mac, drag files or folders onto the notch or use the Share menu to send them to your phone. Share a link with "Open on Mac" (or "Open on PC") to open it in your computer's browser, and send the page you're reading there to your phone.

SCREENSHOTS
Screenshots you take on your phone can appear on your Mac or PC straight away.

MUSIC
Control music playing on your computer from your phone's media controls, including Music, Spotify and, with the free browser extension, YouTube and other sites. Move what's playing from one device to the other, at the same spot.

SCREEN MIRRORING
See your phone's screen in a window on your Mac or PC. With the optional clipboard and controls setting, click, scroll and type to use your phone from your computer.

AND MORE
• Phone battery on your computer
• Ring your phone from your Mac or PC to find it
• Live activities for timers, rides, deliveries and downloads, next to the notch on a Mac
• An alert when you leave Wi-Fi range of your computer, so you don't leave your phone behind
• A home-screen widget that changes with its size

PRIVATE BY DESIGN
• No account and no sign-in
• No servers: your devices connect directly on your Wi-Fi
• Everything is encrypted with a key only your two devices know
• No ads, no tracking, no analytics
• Open source, so anyone can check

YOU'LL NEED
• The free Mac n Droid app on your computer, from the Mac n Droid website: Mac (macOS 14 or later), Windows 10 or 11, or Linux (beta)
• Your phone and computer on the same Wi-Fi network

Every feature is optional. Mac n Droid asks for each permission only when you turn on the feature that needs it, and explains why first.

Mac n Droid isn't affiliated with Apple, Microsoft or Google. Mac is a trademark of Apple Inc. Windows is a trademark of Microsoft Corporation.
```

**App category:** Tools · **Tags:** Productivity, Utilities, File transfer

**Developer name:** Design n Build Studio

**Contact details:** email **help.macndroid@gmail.com** (shown publicly). The website is the Mac n Droid site.

**Graphics**
- App icon: 512 × 512 PNG, no transparency (`android/` launcher icon at 512 px).
- Feature graphic: 1024 × 500 PNG or JPG.
- Phone screenshots: 2 to 8, 1080 × 1920 or larger, 9:16. Suggested set: Home, notification on the Mac notch,
  Messages on the Mac, share sheet with Open on Mac / Send to Mac, Clipboard history, Files.

---

## Privacy policy (Policy → App content → Privacy policy)

The URL of `site/privacy.html` once the site is online, for example `https://<site>/privacy.html`.

---

## App access (Policy → App content → App access)

Choose **All or some functionality is restricted**, then add these instructions:

```
Mac n Droid is a companion app for a computer. Most features need the free Mac n Droid app for Mac (macOS 14 or later), Windows 10 or 11, or Linux (beta) on the same Wi-Fi network. No account or login is needed.

To test:
1. Install Mac n Droid on a Mac from <site URL>.
2. On the Mac, open Mac n Droid and click Pair a Phone. A QR code appears.
3. On the phone, open Mac n Droid and tap Scan QR code.
4. Follow the "Finish setup" list on the phone's Home screen to turn on each feature.

If you can't use a Mac, this video shows every feature working with a phone and a Mac: <video URL>
```

---

## Ads

**Does your app contain ads?** No.

---

## Content rating (IARC questionnaire)

- **Category:** All other app types (utility, productivity, communication or other).
- Violence, sexuality, language, controlled substances, crude humour: **No** to all.
- Gambling or simulated gambling: **No**.
- **Does the app allow users to interact or exchange content with other users?** **Yes**. You can send
  text messages to your contacts from the Mac. This adds the "Users Interact" note but keeps the rating at
  Everyone, PEGI 3.
- Does the app share the user's location with other users? **No**.
- Does the app allow purchases of digital goods? **No**.
- Is the app a web browser or search engine? **No**.
- Is the app primarily news or educational? **No**.

Expected result: **Everyone / PEGI 3 / USK 0**, with "Users Interact".

---

## Target audience and content

- **Target age groups:** 13–15, 16–17 and 18 and over. Nothing under 13: that would put Mac n Droid in
  the Families program, which has extra rules about SMS and accessibility. Leave "Restrict users that
  Google has determined to be minors" unticked (the Everyone rating lets anyone download it).
- **Could the app unintentionally appeal to children?** No.

---

## Data safety

Background: Play counts data as *collected* only when it leaves the device and the developer or another
company can read it. Mac n Droid's own data goes only to the user's own Mac, end-to-end encrypted with a key
that only those two devices hold. Google's guidance says end-to-end encrypted data that only the sender and
recipient can read doesn't need to be disclosed.

The one exception is Google's QR code scanner (ML Kit, in Google Play services). It sends basic diagnostics
(device model, Android version, error codes) to Google. See
https://developers.google.com/ml-kit/android-data-disclosure.

**Answers:**

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **Yes** |
| Is all user data collected by your app encrypted in transit? | **Yes** |
| Do you provide a way for users to request that their data is deleted? | **No**. The developer holds no user data; only Google's diagnostics. |
| Data types | **App info and performance → Diagnostics** only |
| Diagnostics: collected or shared? | **Collected**, not shared |
| Processed ephemerally? | No |
| Required or optional? | Required (used when you scan the pairing code) |
| Purpose | **App functionality**, **Analytics** |

---

## Government apps, financial features, health, news

No to all.

---

## Sensitive permission declarations

Play asks for each of these when you upload an App Bundle that includes them. Each needs a short video
(an unlisted YouTube link is fine) that shows the feature in use, starting with the in-app explanation.

### SMS (READ_SMS, SEND_SMS)

- **Core functionality:** Cross-device synchronization or transfer of SMS or calls.
- **Description:**

```
Mac n Droid shows the user's text messages on their own paired Mac and lets them reply and start new conversations from the Mac. Messages are read on the phone and sent directly to the user's Mac over their local Wi-Fi, end-to-end encrypted with a key created when they paired the two devices. They're never sent to the developer or to any server. Messages is an optional feature: the app asks for SMS access only when the user opens Messages on the Mac or turns it on.
```

- **Video:** turn on Messages → permission prompt → message appears on the Mac → reply from the Mac → reply
  arrives on the other phone.

### Accessibility service

Mac n Droid has **one** optional service, **Mac n Droid clipboard and controls**. It isn't an accessibility
tool, so declare `isAccessibilityTool = false` (also set in `res/xml/copy_watcher.xml`).

- **Core functionality to select:** Remote control of the device (from the user's own paired computer). Also
  mention automatic clipboard sync, opening links from the computer and notification/live-activity handling in
  the description below.
- **Prominent disclosure:** the in-app dialog "Clipboard and controls" (onboarding step 2 and the Home tab)
  shows before Android's settings open, says what the service looks at and where data goes, and has
  **Agree and continue** / **Not now** buttons. Without agreement, Android's settings never open.

**Description (paste into the declaration form):**

```
Mac n Droid connects an Android phone to the user's own computer (Mac, Windows or Linux) over their local Wi-Fi, end-to-end encrypted. The optional "Mac n Droid clipboard and controls" accessibility service lets the user:

1. Control their phone from their computer: while they mirror the phone's screen to their own paired computer, their clicks and typing in that window become taps, swipes and typing on the phone, plus Back, Home and Recents. The service performs gestures and types only in response to the user's own input in that window, never on its own.
2. Copy on the phone and paste on the computer: since Android 10, only the foreground app can read the clipboard, so the service notices when the user taps a Copy button and sends what they copied to their own computer. Passwords marked as sensitive by password managers are never sent.
3. Open links the user sends from their computer right away, start music on the phone from the computer, and keep a timer or map showing on the computer while that app is open on the phone. These need the app to know which app is in the foreground and to act from the background on the user's request.

The service reads only the label of the view the user taps (to tell whether it's Copy), the package name of the foreground app, and the text field the user types into from the computer. It doesn't collect, store or log screen content. Data goes only to the user's own paired computer, encrypted, never to the developer or any server. The feature is optional: pairing and all other features work without it. Before Android's settings open, the app shows a disclosure explaining all of this and asks the user to agree.
```

**Video (one recording, about 90 seconds; record on a phone, show the computer by switching to it or with a
second camera):**

1. Fresh install → welcome screen → **Get started** → **Make it yours**.
2. Tap **Enable** on *Clipboard and controls* → the disclosure dialog appears; scroll through it slowly →
   **Agree and continue**.
3. Android's Accessibility settings → Installed apps → *Mac n Droid clipboard and controls* → turn it on →
   accept Android's prompt → back to the app; the card says **Enabled**.
4. **Continue to pairing** → scan the QR code on the computer → connected.
5. Remote control: on the computer, open Phone Screen → click an app icon, scroll, type in a search box → it
   happens on the phone.
6. Clipboard: copy some text in a phone app (e.g. Chrome) → paste it on the computer.
7. Links: on the computer, send a link to the phone → it opens on the phone.
8. Turning it off: Home tab → *Setup checklist* or the switch → dialog → settings → off.

> **Risk:** Google sometimes rejects accessibility use that isn't for people with disabilities. Remote
> control from the user's own computer is an accepted kind of use and is the main purpose declared here;
> comparable apps that combine remote control and clipboard in one disclosed service have been approved. If
> Google objects to the clipboard part, the fallback is to drop automatic copying from the Play build (the
> Send clipboard button and tile keep working) and keep the rest.

### Foreground service types

- **connectedDevice**

```
Keeps the encrypted connection to the user's paired Mac open so phone notifications, calls and messages appear on the Mac straight away. The service runs only while the phone is paired with a Mac, and shows an ongoing notification. Stopping it would mean notifications and calls reach the Mac late or not at all.
```

- **mediaProjection**

```
Used only for screen mirroring, which the user starts from their Mac. Android shows its screen-capture consent prompt each time. The screen is streamed live to the user's own Mac over the local network and never recorded or saved.
```

- **Video:** the ongoing notification while connected, and a mirroring session starting.

### Photo and video permissions (READ_MEDIA_IMAGES, READ_MEDIA_VIDEO)

Each box takes at most 250 characters.

**Read media images:**

```
Users browse their whole photo library from their own paired Mac, and new screenshots are sent to the Mac as they're taken. Both run from the Mac without the user picking items on the phone, which a picker can't do. Photos go only to the user's Mac.
```

**Read media video:**

```
The Mac's Photos view shows the user's videos alongside their photos, so they can browse and copy them from their own paired Mac. This runs from the Mac without picking items on the phone, which a picker can't do. Videos go only to the user's Mac.
```

> **Risk:** Google allows broad photo access only when it's central to the app. This may be rejected. If
> so, publish the Play version without automatic screenshots (sending photos by hand already uses the
> system share sheet and picker).

### Battery optimisation (REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)

There's no form for this, but the use has to qualify. Mac n Droid qualifies as a companion app that has to
stay connected to another device. Keep the in-app explanation before asking.

---

## Release checklist

1. Developer account: one-time US $25 fee and identity verification.
2. **New personal accounts:** a closed test with at least 12 testers opted in for 14 days in a row is
   required before applying for production.
3. **App signing:** when creating the app, choose to use your own key and upload the existing release key
   (Play Console shows the steps, using `pepk`). Play and GitHub versions can then update over each other.
4. Upload `app-release.aab` (Android App Bundle) from `android/app/build/outputs/bundle/release/`, built
   with `./gradlew bundleRelease`.
5. Fill in every App content section above, then send the closed test for review.
