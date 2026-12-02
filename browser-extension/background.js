// Talks to the Mac n Droid app on this Mac (ws://127.0.0.1:47809, never the internet).
const URL_ = "ws://127.0.0.1:47809/";
let ws = null;
let open = false;
let status = { app: false, connected: false, phone: "" };
const tabs = new Map();      // tabId → last media state
const artSent = new Map();   // tabId → art URL already sent

function send(m) {
  if (open) { try { ws.send(JSON.stringify(m)); } catch (e) { /* closed */ } }
}

// Connects only when there's a reason to (something playing, the popup, a menu click) and waits longer
// after each failure, so a Mac n Droid app that isn't running doesn't fill the browser's error list:
// the browser logs every refused connection, even though it's handled here.
let failures = 0;
let lastTry = 0;
const waiters = [];

function backoff() { return Math.min(5 * 60_000, 15_000 * 2 ** Math.max(0, failures - 1)); }

function connect(force = false) {
  if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) return;
  if (!force && failures > 0 && Date.now() - lastTry < backoff()) return;
  lastTry = Date.now();
  try { ws = new WebSocket(URL_); } catch (e) { return; }
  ws.onopen = () => {
    open = true;
    failures = 0;
    status.app = true;
    artSent.clear();
    for (const [tab, s] of tabs) forwardMedia(tab, s);
  };
  ws.onmessage = (e) => {
    let m;
    try { m = JSON.parse(e.data); } catch (_) { return; }
    if (m.t === "status") {
      status = { app: true, connected: !!m.connected, phone: m.phone || "" };
      updateMenus();
      while (waiters.length) waiters.shift()();
    } else if (m.t === "cmd" && typeof m.tab === "number") {
      chrome.tabs.sendMessage(m.tab, { t: "cmd", cmd: m.cmd }).catch(() => {});
    }
  };
  ws.onclose = () => {
    if (!open) failures++;
    open = false;
    status = { app: false, connected: false, phone: "" };
    updateMenus();
    while (waiters.length) waiters.shift()();
  };
  ws.onerror = () => {};
}

/** Connects now (for the popup or a menu click) and waits briefly for the app's status. */
function connectNow() {
  if (open) return Promise.resolve();
  return new Promise((resolve) => {
    waiters.push(resolve);
    setTimeout(resolve, 1500);
    connect(true);
  });
}

const anythingPlaying = () => [...tabs.values()].some((s) => s.playing);

// While connected: keeps the connection (and this worker) alive. Otherwise retries only while
// something is playing, so the phone picks it up once the app starts.
setInterval(() => { if (open) send({ t: "ping" }); else if (anythingPlaying()) connect(); }, 20000);
chrome.alarms.create("reconnect", { periodInMinutes: 1 });
chrome.alarms.onAlarm.addListener(() => { if (anythingPlaying()) connect(); });
chrome.runtime.onStartup.addListener(() => attachToOpenTabs());
chrome.runtime.onInstalled.addListener((d) => {
  setUpMenus();
  attachToOpenTabs();
  // A new install: the setup page says to get the app and pair a phone, and ticks each step off as it happens.
  if (d.reason === "install") chrome.tabs.create({ url: chrome.runtime.getURL("welcome.html") });
});

// Browsers only add content scripts to pages loaded after the extension: add it to tabs already open
// (a YouTube tab playing when the extension was installed or updated).
async function attachToOpenTabs() {
  const all = await chrome.tabs.query({ url: ["http://*/*", "https://*/*"] });
  for (const t of all) {
    chrome.scripting.executeScript({ target: { tabId: t.id, allFrames: false }, files: ["content.js"] }).catch(() => {});
  }
}
connect();

async function artData(url) {
  try {
    const r = await fetch(url);
    if (!r.ok) return "";
    const buf = new Uint8Array(await r.arrayBuffer());
    if (buf.length > 2_000_000) return "";
    let s = "";
    for (let i = 0; i < buf.length; i += 0x8000) s += String.fromCharCode.apply(null, buf.subarray(i, i + 0x8000));
    return btoa(s);
  } catch (e) { return ""; }
}

async function forwardMedia(tab, s) {
  const m = { t: "media", tab, site: s.site, title: s.title, artist: s.artist, album: s.album,
              playing: s.playing, dur: s.dur, pos: s.pos, canNext: s.canNext, canPrev: s.canPrev };
  if (s.url) m.url = s.url;
  if (s.art && artSent.get(tab) !== s.art) {
    artSent.set(tab, s.art);
    const data = await artData(s.art);
    if (data) m.art = data;
  }
  send(m);
}

chrome.runtime.onMessage.addListener((m, sender, reply) => {
  const tab = sender.tab && sender.tab.id;
  if (m.t === "media" && tab != null) {
    tabs.set(tab, m);
    if (m.playing) connect();
    forwardMedia(tab, m);
  } else if (m.t === "media_end" && tab != null) {
    tabs.delete(tab);
    artSent.delete(tab);
    send({ t: "media_end", tab });
  } else if (m.t === "status") {
    connectNow().then(() => {
      const playing = [...tabs.values()].sort((a, b) => (b.playing ? 1 : 0) - (a.playing ? 1 : 0))[0];
      reply({ ...status, media: playing ? { title: playing.title, site: playing.site, playing: playing.playing } : null });
    });
    return true;
  } else if (m.t === "theme") {
    setThemeIcon(!!m.dark);
  } else if (m.t === "send_url") {
    sendUrl(m.url, m.tab).then(reply);
    return true;
  }
});

chrome.tabs.onRemoved.addListener((tab) => {
  if (tabs.delete(tab)) send({ t: "media_end", tab });
  artSent.delete(tab);
});

// `tab`: the tab the page is in. When that tab is playing, the phone carries on from the same spot and it
// stops here, so it doesn't play on both.
async function sendUrl(url, tab) {
  if (!/^https?:\/\//.test(url || "")) return { ok: false, error: "Only web pages can be opened on your phone." };
  await connectNow();
  if (!open) return { ok: false, error: "Open the Mac n Droid app first." };
  if (!status.connected) return { ok: false, error: "Your phone isn't connected." };
  const s = tab != null ? tabs.get(tab) : null;
  if (s && s.playing) {
    url = withTime(url, s.pos || 0);
    chrome.tabs.sendMessage(tab, { t: "cmd", cmd: "pause" }).catch(() => {});
  }
  send({ t: "send_url", url });
  return { ok: true };
}

// YouTube pages start at `t`.
function withTime(url, seconds) {
  try {
    const u = new URL(url);
    if (seconds < 5 || !(u.hostname.endsWith("youtube.com") || u.hostname === "youtu.be")) return url;
    u.searchParams.set("t", `${Math.floor(seconds)}s`);
    return u.toString();
  } catch { return url; }
}

// Right-click → "Open Link on Your Phone" / "Open Page on Your Phone".
function setUpMenus() {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({ id: "link", title: "Open Link on Your Phone", contexts: ["link"] });
    chrome.contextMenus.create({ id: "page", title: "Open Page on Your Phone", contexts: ["page"] });
    updateMenus();
  });
}

function updateMenus() {
  // Always clickable: the click connects first, so the menu works even before anything has played.
}

chrome.contextMenus.onClicked.addListener(async (info, tab) => {
  const r = info.menuItemId === "link" ? await sendUrl(info.linkUrl) : await sendUrl(tab && tab.url, tab && tab.id);
  // A short "!" on the toolbar icon when it didn't work (app closed or phone not connected).
  chrome.action.setBadgeBackgroundColor({ color: r.ok ? "#0DA457" : "#B3261E" });
  chrome.action.setBadgeText({ text: r.ok ? "✓" : "!" });
  chrome.action.setTitle({ title: r.ok ? "Mac n Droid" : r.error });
  setTimeout(() => { chrome.action.setBadgeText({ text: "" }); chrome.action.setTitle({ title: "Mac n Droid" }); }, 3000);
});

// White logo on dark toolbars, dark-grey logo on light ones (the page reports the browser's theme).
let iconDark = null;
function setThemeIcon(dark) {
  if (dark === iconDark) return;
  iconDark = dark;
  const v = dark ? "" : "-dark";
  chrome.action.setIcon({ path: { 16: `icons/icon${v}-16.png`, 32: `icons/icon${v}-32.png` } }).catch(() => {});
}
