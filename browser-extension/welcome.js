// Setup page: opens when the extension is installed (and from the popup while something's missing). Checks every
// few seconds whether the Mac n Droid app is running and a phone is connected, and ticks off each step.
const $ = (id) => document.getElementById(id);

const ua = navigator.userAgent;
const os = /Mac OS X|Macintosh/.test(ua) ? "Mac" : /Windows/.test(ua) ? "Windows" : /Linux|CrOS/.test(ua) ? "Linux" : "";
if (os) {
  $("download").textContent = `Download for ${os}`;
  $("app-text").textContent = os === "Mac"
    ? "Download Mac n Droid for Mac (macOS 14 or later), drag it to Applications and open it. It's free."
    : `Download Mac n Droid for ${os}, install it and open it. It's free.`;
}

function step(id, state) {
  const li = $(id);
  li.classList.toggle("done", state === "done");
  li.classList.toggle("current", state === "current");
}

let wasReady = false;
function show(s) {
  s = s || {};
  step("s-app", s.app ? "done" : "current");
  $("app-state").textContent = s.app ? "Mac n Droid is running" : "Not found yet. Open Mac n Droid if it's installed.";
  step("s-phone", s.connected ? "done" : s.app ? "current" : "");
  $("phone-state").textContent = s.connected ? `Connected to ${s.phone || "your phone"}`
    : s.app ? "Waiting for your phone…" : "Waiting for step 1";
  const ready = !!(s.app && s.connected);
  step("s-try", ready ? "current" : "");
  $("title").textContent = ready ? "You're all set" : "Set up Mac n Droid";
  $("lead").textContent = ready
    ? "Mac n Droid is running and your phone is connected. Here's what you can do from this browser."
    : "This extension works with the free Mac n Droid app on this computer, which connects to your Android phone. Two steps and you're done.";
  if (ready && !wasReady) document.title = "Mac n Droid is ready";
  wasReady = ready;
}

function check() {
  if (document.hidden) return;
  chrome.runtime.sendMessage({ t: "status" }, show);
}
check();
setInterval(check, 4000);
document.addEventListener("visibilitychange", check);
