// Renders store/graphics/play-feature-graphic.png (1024 × 500, no alpha) from play-feature.html.
//   NODE_PATH=<folder with playwright> node store/graphics/src/play-feature.mjs
import { createRequire } from "module";
import path from "path";
import { execFileSync } from "child_process";
import { fileURLToPath } from "url";
const require = createRequire(import.meta.url);
const { chromium } = require("playwright");
const here = path.dirname(fileURLToPath(import.meta.url));
const out = path.resolve(here, "../play-feature-graphic.png"), big = path.join(here, ".play-feature@2x.png");
const b = await chromium.launch();
const p = await b.newPage({ viewport: { width: 1024, height: 500 }, deviceScaleFactor: 2 });
await p.goto("file://" + path.join(here, "play-feature.html"), { waitUntil: "networkidle" });
await p.evaluate(() => document.fonts.ready);
await p.screenshot({ path: big });
await b.close();
execFileSync("ffmpeg", ["-y", "-loglevel", "error", "-i", big, "-vf", "scale=1024:500:flags=lanczos", "-pix_fmt", "rgb24", out]);
execFileSync("rm", ["-f", big]);
console.log("✓", out);
