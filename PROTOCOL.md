# Mac n Droid wire protocol (v1)

Local-network only. The Mac is the **server**, the phone is the **client**.

## Discovery & pairing
- Mac listens on TCP **47800** (falls back to a random port) and advertises Bonjour `_macndroid._tcp` with TXT `id=<macId>`.
- Mac shows a QR code:
  `https://play.google.com/store/apps/details?id=app.macndroid#macndroid://pair?v=1&id=<macId>&k=<pairingKey base64url>&p=<port>&h=<ip1,ip2>&n=<Mac name>`
- A phone without the app opens the Google Play page. The pairing part after `#` is a URL fragment, which
  is never included in web requests. The app reads the `macndroid://pair?…` part after `#`
  (and still accepts it on its own, from **Copy Pairing Link**).
- The Windows and Linux apps add `o=windows` / `o=linux` (and `"os"` in their hello), so the phone says "PC"
  instead of "Mac". A hello without `os` is a Mac.
- `k` is a random 32-byte secret generated on the Mac. Whoever holds it is trusted. "Reset pairing" on the Mac rotates it.
- Phone reconnects by trying the last known IPs, then Bonjour (matching TXT `id`).

## Framing
Every frame: `uint32 big-endian length` + `payload` (max 8 MiB).

## Handshake (plaintext JSON frames)
1. phone → mac `{"t":"hello","v":1,"phoneId":"…","nonce":"<16 random bytes, base64>"}`
2. mac → phone `{"t":"hello","v":1,"macId":"…","nonce":"<16 random bytes, base64>","name":"…"}`

Session key = `HMAC-SHA256(pairingKey, "mnd-v1" ‖ phoneNonce ‖ macNonce)`.

## Encrypted frames
AES-256-GCM, payload = `ciphertext ‖ 16-byte tag`.
Nonce (12 bytes) = `uint32 direction` ‖ `uint64 counter` (big-endian). Direction 1 = phone→mac, 2 = mac→phone. Each side counts from 0. A frame that fails to decrypt (wrong key, replay, reorder) closes the connection.

The first encrypted frame from the phone must be `device`; the Mac answers `welcome` (`name`). If the phone sees the socket close before `welcome`, its pairing key is wrong and it should ask the user to re-pair.

## Messages (JSON, field `t` = type)
| t | Direction | Fields |
|---|---|---|
| `device` | P→M | `name`, `model`, `os` |
| `battery` | P→M | `level` (0-100), `charging` (bool) |
| `notif` | P→M | `key`, `pkg`, `app`, `title`, `text`, `time` (ms), `call` (bool), `actions: [{i, title, reply}]`, `icon` (base64 PNG, optional, sent once per app per session) |
| `notif_removed` | P→M | `key` |
| `notif_dismiss` | M→P | `key` |
| `notif_action` | M→P | `key`, `i`, `text` (for reply actions) |
| `clip` | both | `text`, `explicit` (bool — user pressed "send") |
| `ring` / `ring_stop` | M→P | — |
| `file_start` | both | `id`, `name`, `size`, `mime` |
| `file_chunk` | both | `id`, `data` (base64, ≤256 KiB raw) |
| `file_end` | both | `id` |
| `ping` / `pong` | both | — (keep-alive every 20 s) |

## v0.7 additions

| Message | Direction | Fields |
|---|---|---|
| `mirror_start` / `mirror_stop` | Mac → phone | Start/stop screen mirroring. The phone shows Android's capture consent dialog every time. |
| `mirror_cfg` | phone → Mac | `w`, `h`, `d` (base64 H.264 SPS+PPS, Annex B). Sent before the first key frame and after rotation. |
| `mirror_frame` | phone → Mac | `k` (key frame), `d` (base64 H.264 access unit, Annex B). Frames are dropped under congestion until the next key frame. |
| `mirror_key` | Mac → phone | Decoder needs a fresh key frame + config. |
| `mirror_stopped` | phone → Mac | `reason` = `denied` if the user declined. |
| `input` | Mac → phone | Gesture `p` = [[x,y]…] normalized 0…1, `dur` ms; or `key` = back/home/recents/notifications/quick_settings/lock/screenshot/backspace/enter; or `text`. Injected by the accessibility service. |
| `input_unavailable` | phone → Mac | The accessibility service is off, so control isn't possible. |
| `live` / `live_end` | phone → Mac | Live activity: `key`, `pkg`, `app`, `kind` (call/timer/stopwatch/progress/status), `title`, `text`, `short`, `when` (chronometer base, ms), `progress`, `max`, optional `icon`. |
| `media` | phone → Mac | `active`; `title`, `artist`, `album`, `duration`, `playing`, `position` at `positionAt` (wall ms), `speed`, `canPrev/canNext/canSeek`, `art` (base64 JPEG, only when the track changes). |
| `media_cmd` | Mac → phone | `cmd` = play/pause/toggle/next/prev/seek, `pos` ms. |

Screenshots taken on the phone are sent as `file_start … file_end` with `clip: true`.

A folder is sent as one zip of the folder (the folder itself at the top), named `<folder>.zip`, with
`folder: true` on `file_start`. The receiver unpacks it into a folder in Downloads (on the phone,
Downloads/Mac n Droid), keeping the subfolders and dropping `..`, `__MACOSX` and `.DS_Store`. A receiver
that doesn't know the flag just saves the zip.

## v0.8 additions

- `notif` gains `cat`: messages, calls, email, social, shopping, finance, media, travel, work, news, games, system, other (worked out on the phone from the package, notification category and Play category).
- `media` is now sent per player with `id` (package name) and `since` (wall ms it started playing, 0 when paused); `media_end` {`id`} removes a player. `media_cmd` takes `id` to target a player.
- `live` gains `paused` (ms, ≥0 when a stopwatch/timer is paused). Android 17 `MetricStyle` notifications are read from `android.metrics`. A live notification removed while its own app is in the foreground is held until the app is left.

## v0.9 additions
| Message | Direction | Fields | Meaning |
|---|---|---|---|
| `bye` | Mac → phone | `reason`: `sleep` \| `quit` | The Mac is about to sleep or quit. The coming disconnect is expected, so the phone won't raise a left-behind alert. |
| `input` | Mac → phone | `key`: `volume_up` \| `volume_down` | Changes the phone's volume. Works without the accessibility service. |

`input_unavailable` (phone → Mac) now also makes the phone show a one-time notification that opens the
accessibility settings for **Mac n Droid clipboard and controls** (since 0.13 one service covers automatic
copying, phone control, links that open by themselves and music started from the computer).

## v0.10 additions
| Message | Direction | Fields | Meaning |
|---|---|---|---|
| `notif` actions | phone → Mac | `opens` (bool) | The action opens a screen on the phone (e.g. Gmail's Reply, which has no inline reply). The Mac labels it "Reply on Phone". |
| `open_url` | both | `url` (http/https only) | Link handoff: open this link in the other device's browser. The phone opens it directly when an accessibility service is on and the screen is on; otherwise it posts a "Link from Mac" notification. |
| `clip_history` | Mac → phone | `items`: [{`id`, `kind` text\|image, `text`, `truncated`, `thumb` (base64 JPEG), `from` mac\|phone, `time` ms}] | The last 20 copies on either device. The Mac keeps the list and sends it after every change and on connect. |
| `clip_get` | phone → Mac | `id` | Put that history item on the phone's clipboard (sent back as `clip` or a clip image transfer). |
| `clip_use` | phone → Mac | `id` | Put that history item on the Mac's clipboard. |
| `mac_media_want` | phone → Mac | `on` | Whether the phone shows "Music on your Mac". Sent on connect and when the setting changes. |
| `mac_media` / `mac_media_end` | Mac → phone | `app`, `title`, `artist`, `album`, `playing`, `dur` s, `pos` s, `art` (base64 JPEG, when the track changes) | What's playing in Music or Spotify on the Mac. |
| `mac_media_cmd` | phone → Mac | `cmd`: play \| pause \| toggle \| next \| prev | Controls the Mac player (AppleScript). |
| `sms_threads` | Mac → phone, then phone → Mac | reply: `threads`: [{`id`, `address`, `name`, `snippet`, `date` ms, `unread`, `out`}] | Latest SMS conversations. |
| `sms_thread` | Mac → phone `id`, then phone → Mac | reply: `id`, `messages`: [{`id`, `body`, `date`, `out`, `failed`, `pending`}] | Last 200 texts in one conversation, oldest first. |
| `sms_send` | Mac → phone | `address`, `text`, `id` (Mac's local id) | Send a text. |
| `sms_sent` | phone → Mac | `id`, `ok` | Result of a send. |
| `sms_changed` | phone → Mac | | A text arrived or was sent; the Mac refreshes. |
| `sms_unavailable` | phone → Mac | `reason`: off \| permission | Messages on Mac is off, or SMS access wasn't given. |
| `sms_send` | Mac → phone | `thread` (optional) | Reply in an existing conversation. With `thread`, `address` may be empty. Google Messages chat (RCS) conversations are replied to through the chat's notification when it's still on the phone. |
| `sms_threads` items | phone → Mac | `reply` (bool) | Whether replying is possible (short codes and business senders can't be replied to). |
| `contacts_search` | Mac → phone | `q` | Search the phone's contacts (New Message). |
| `contacts` | phone → Mac | `q`, `results`: [{`name`, `number`, `label`}], `permission` | Search results (`permission` false when contacts access is off). |
| `clip_clear` | phone → Mac | | Clear the clipboard history on both devices (the Mac sends back an empty `clip_history`). |

### Browser extension link (v0.10; Windows and Linux since v0.13)
The extension connects to the Mac n Droid app (Mac, Windows or Linux) over a WebSocket at `ws://127.0.0.1:47809`. It listens on
127.0.0.1 only and accepts only browser-extension origins (`chrome-extension://`, `moz-extension://`,
`safari-web-extension://`), so web pages can't connect. Messages are JSON with a `t` field:

| Message | Direction | Fields | Meaning |
|---|---|---|---|
| `status` | app → extension | `connected`, `phone` | Whether a phone is connected, and its name (for the menus and popup). |
| `media` | extension → app | `tab`, `site`, `title`, `artist`, `album`, `playing`, `dur`, `pos`, `canNext`, `art` (base64 image, when it changes) | A tab is playing or paused. The newest playing source (browser tab, Music or Spotify) is what the phone controls. |
| `media_end` | extension → app | `tab` | The tab stopped or closed. |
| `cmd` | app → extension | `tab`, `cmd`: play \| pause \| toggle \| next \| prev | From the phone's media controls. |
| `send_url` | extension → app | `url` (http/https) | Open this page on the phone (`open_url`). |
| `ping` | extension → app | | Keep-alive. |

## v0.13 additions
| Message | Direction | Fields | Meaning |
|---|---|---|---|
| `volume` | phone → Mac | `vol` 0–100 | The phone's media volume, on connect and when it changes. The Mac shows a slider with the phone's music. |
| `volume_set` | Mac → phone | `vol` 0–100 | Set the phone's media volume (no accessibility service needed). |
| `mac_media` | Mac → phone | + `vol` 0–100, `muted`, `fixed` | The Mac's output volume with what's playing. `fixed`: this output can't be changed (some HDMI/USB). |
| `mac_volume` | Mac → phone | `vol`, `muted`, `fixed` | The Mac's volume changed. The phone shows it as a remote (Cast-style) volume for "Music on your Mac". |
| `mac_volume_set` | phone → Mac | `vol` 0–100 | Set the Mac's output volume. |
| `media_limited` | phone → Mac | `id`, `reason`: `background` | The phone was asked to start a player but Android 17+ will mute it (an app that starts playing in the background is muted unless the asking app may act in the background, e.g. through an enabled accessibility service). The Mac explains this. |

## v0.13 additions: Photos

The Mac's Photos pane browses the phone's photos and videos. Nothing is sent unless the Mac asks.

| Message | Direction | Fields | Meaning |
|---|---|---|---|
| `gallery_list` | Mac → phone | `offset`, `limit` (≤ 300), `kind`: `all` \| `photos` \| `videos`, `album` (optional bucket id) | Ask for one page, newest first. |
| `gallery` | phone → Mac | `offset`, `kind`, `album`, `access`: `full` \| `photos` \| `partial` \| `none` \| `off` (turned off on the phone; the Mac clears what it showed), `total`, `items` [{`id` (`i…` photo, `v…` video), `v`, `name`, `date` ms, `size`, `w`, `h`, `dur` ms, `mime`}], `albums` [{`id`, `name`, `count`}] (first page only) | One page. |
| `gallery_thumbs` | Mac → phone | `ids` (≤ 60), `size` px | Ask for thumbnails. |
| `gallery_thumb` | phone → Mac | `id`, `d` (base64 JPEG) or `missing` | One thumbnail. |
| `gallery_get` | Mac → phone | `id`, `mode`: `view` \| `save` | Send the original through the normal file transfer; its `file_start` carries `gallery` (the id) and `view`. `view` files go to the Mac's cache and open in Quick Look; `save` files go to Downloads. |
| `gallery_ask` | Mac → phone | — | The phone shows a notification that asks for photo and video access. |
| `gallery_access` | phone → Mac | `access` | Access changed; the Mac loads the library again. |

## v0.14 additions: Pause sharing

| Type | Dir | Fields |
|---|---|---|
| `paused` | P→M | `on` (bool), `until` (ms since 1970; 0 = until the person resumes). Sent when sharing is paused or resumed, and on connect while paused. |

While paused the phone stays connected but sends only `ping`, `pong`, `hello`, `device`, `battery`, `paused`,
`ring_stopped` and messages that switch things off (`gallery_access`, `mac_media_want`, `notif_removed`,
`live_end`, `media_end`, `mirror_stopped`). From the computer it accepts only `ring`, `ring_stop` and `bye`;
a `mirror_start` is answered with `mirror_stopped` (`reason: "paused"`). Computers that don't know `paused`
simply see a quiet connection.

## v0.14 additions: Single-use pairing, approving new phones, forward secrecy
Backward compatible both ways: a side that doesn't send the new fields gets the v1 behaviour above.

**Keys.** The QR's `k` is now an *invite key*. A phone that pairs with it gets its own *device key*, and the
invite key is replaced, so the QR (and any screenshot or copied link of it) works once.

**Hello.** The phone adds `"v":2`, `"use":"invite"|"device"` (which key it holds) and `"eph"` (a fresh P-256
public key, X9.63 uncompressed, base64). A computer that understands it answers with `"v":2` and its own `"eph"`.
The session key is then
`HMAC-SHA256(baseKey, "mnd-v2" ‖ phoneNonce ‖ macNonce ‖ phoneEph ‖ macEph ‖ ECDH(phoneEph, macEph))`
(ECDH = the 32-byte x coordinate), so recorded traffic can't be decrypted later even with the key.
`baseKey` = the device key for `use:"device"` (the phone id must match), otherwise the invite key.

**Pairing with the invite key** (after the phone's `device` frame):
- No phone paired yet, or the same phone again: `welcome` carries `"deviceKey"` (32 bytes, base64). The phone
  saves it and sends `{"t":"key_saved"}`; then the computer replaces the invite key (new QR).
- A different phone is paired: the computer sends `{"t":"approval","by":"<paired phone>"}` instead of
  `welcome` and asks on screen; the paired phone, if connected, gets
  `{"t":"approve_request","id":"…","name":"<new phone>"}` and may answer `{"t":"approve","id":"…","allow":bool}`.
  First answer wins, 2 minutes at most. Allowed: the old phone gets `{"t":"unpaired","by":"<new phone>"}` and is
  dropped, the new one gets `welcome` + `deviceKey`. Denied or timed out: `{"t":"denied"}`, the connection
  closes, and the invite key is replaced either way.
- A phone that doesn't send `use` (older app) pairs as before when nothing else is paired; when another phone is
  paired, it's turned away (it can't show the approval).

## v0.14.5 additions: forgetting, a clean start, Play on, timer buttons, resumable transfers
Backward compatible both ways: each side only uses these with a side that announced them.

**Versions and features.** The phone's `device` adds `"app"` (its build number, Android versionCode; 0.14.5 =
37) and `"caps"` (a list). The computer's `welcome` adds its own `"caps"`. Defined so far:
- `files2`: resumable transfers and the free-space check (below).
- `play_on` (computers): understands `play_on_phone` / `play_on_computer` (below).

**Forgetting.**
- Unpaired on the phone: the phone sends `{"t":"unpair"}` before it disconnects. The computer forgets it, as if
  Forget Phone was chosen there, but doesn't send anything back.
- Forget Phone on the computer: a phone with `app` ≥ 37 gets `{"t":"unpaired","reason":"forgotten"}` (no `by`),
  shows "Not paired with <computer> anymore", and clears its pairing. Older phones aren't told; their key
  simply stops working.
- When a different phone pairs (allowed in place of the old one, or after it was forgotten), the computer drops
  everything it kept from the old one: clipboard history, files, notifications and the app list with its on/off
  choices and logos, texts, photos and unfinished transfers. A phone that pairs with a different computer does
  the same with its clipboard history and file lists.

**Play on.**
- `media` (phone → computer) may carry `"url"`: the exact page for what's playing, when the app shares it, and
  `"mediaId"`: the app's own id (YouTube Music's is the video id).
- For YouTube and YouTube Music without either, the computer opens the top YouTube result for the title and
  channel (the video itself, at the same spot), not a search page.
- Play on <computer>: the computer opens that page (or a search for the title and artist in the same service)
  and sends `media_cmd` `pause` for it.
- Play on phone: the computer sends `open_url` with the page (YouTube gets `t=<seconds>s`, Spotify the track)
  and pauses it locally.
- From the phone's own buttons: `{"t":"play_on_phone"}` asks the computer to do Play on phone for what it's
  playing; `{"t":"play_on_computer","id":"<player id>"}` asks it to do Play on <computer> for that phone player.
- `open_url` for the page that's playing on the sender continues at the same spot and pauses the sender.

**Timer buttons.** `live` (phone → computer) adds `"actions"`, the same list as `notif`. The computer runs one
with `notif_action` (`key` = the live key, `i`).

**Resumable transfers and free space (`files2`).**
- A sender that knows the receiver has `files2` adds `"ready": true` to `file_start` (not for `clip` or Photos
  transfers) and waits, up to 20 s, before sending chunks, for one of:
  - `{"t":"file_ready","id":"…","offset":n}`: send from byte `n` (0 for a new file; more when continuing).
  - `{"t":"file_refuse","id":"…","reason":"space","free":bytes}`: not enough room; the sender shows
    "Not enough space on <device> (<free> free)".
- Receivers check room for every file, asked or not: the file's size plus 200 MB must fit, or it's refused (and
  chunks for that id are ignored).
- If the connection drops mid-transfer between two `files2` devices, the receiver keeps the part it has and the
  sender keeps the file; both show the transfer as paused. When they reconnect, the sender sends `file_start`
  again with the same `id` and `"ready": true`, and the receiver answers with the offset it already has.
  Forgetting the phone, or a different phone pairing, discards both.

**Pause, resume and stop a transfer (`file_ctl`).** Between two devices that both announce `file_ctl` (with
`files2`), either end can send, for a transfer in progress:
- `{"t":"file_pause","id":"…"}`: the sender stops after the current piece and keeps the file; the receiver keeps
  what it has. Both show the transfer as paused (by someone, so it waits for Resume, not for a reconnect).
- `{"t":"file_resume","id":"…"}`: the sender sends `file_start` again with the same `id` and `"ready": true`, and
  the receiver answers with the offset it already has (as after a dropped connection).
- `{"t":"file_cancel","id":"…"}`: both give up on it; the receiver deletes the part it has.
