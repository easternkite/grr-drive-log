# GRR Drive Log · overlay

A transparent 60 fps HUD for the 모닝 그르릉 dashcam footage. It reads the JSON the phone app records
and draws speed, drive time, distance, progress, and a north-up minimap whose Grandeur IG marker turns
with the car.

Two entry points share one painter:

- `src/preview.html` — browser preview with scrubbing and real-time WebM capture.
- `tools/render.mjs` — headless renderer that pipes raw RGBA frames into ffmpeg for a frame-accurate
  clip (this is the path that guarantees alpha).

## Quick start

```bash
cd overlay
npm install                                  # @napi-rs/canvas, used by the CLI and the tests
npm run sample                               # writes samples/sample-drive.json (8.5 km, 10:40)
npm run still                                # writes out/still.png
node tools/render.mjs --log samples/sample-drive.json --out out/drive.webm
npm test
```

`ffmpeg` is found on `PATH` (or through `FFMPEG=...`). When ffmpeg is not installed, the CLI falls back
to the binary bundled with Python's `imageio-ffmpeg`.

## Commands

```bash
# Transparent VP9 WebM (alpha, yuva420p)
node tools/render.mjs --log samples/sample-drive.json --out out/drive.webm

# Transparent ProRes 4444 .mov for Final Cut / Premiere
node tools/render.mjs --log samples/sample-drive.json --format prores --out out/drive.mov

# Chroma-key clip for editors that cannot import alpha
node tools/render.mjs --log samples/sample-drive.json --chroma green --out out/drive-green.webm

# One frame, for checking a moment or a layout
node tools/render.mjs --log samples/sample-drive.json --still 300 --still-out out/frame.png

# A section, at a different size
node tools/render.mjs --log samples/sample-drive.json --from 60 --to 90 --width 1080 --height 1920
```

Options: `--log --out --fps --width --height --from --to --chroma none|green|magenta --crf
--vp9-speed --still --still-out --format webm|prores --no-card --marker`.

### Browser preview

```bash
npm run preview        # python3 -m http.server 8080
# open http://localhost:8080/src/preview.html
```

It loads `samples/sample-drive.json` automatically when served over HTTP; under `file://` pick a log
with **JSON 불러오기**. The canvas sits on a checkerboard so transparency is visible. **WebM 내보내기**
records the canvas through `MediaRecorder` in real time (one pass of the drive); the CLI remains the
deterministic route for final renders.

## How a frame is built

1. `src/schema.js` validates the log the same way the Kotlin codec does.
2. `src/interpolate.js` precomputes cumulative distance and per-sample heading, then interpolates
   position, speed, and heading for any millisecond. Headings cross north the short way; a fix gap
   longer than 5 s holds the car in place instead of sliding it across the map.
3. `src/scene.js` normalizes the track into a unit box with aspect preserved and places the marker.
4. `src/paint.js` draws the HUD with only the Canvas2D API, so the browser and Node produce identical
   pixels. `src/theme.js` holds the palette and a layout that scales from 1920×1080 to portrait.

## Transparency

VP9 alpha in WebM is stored as a second encoded layer, so `ffmpeg -i out.webm` prints `yuv420p` even
when alpha is present. Check it with the libvpx decoder:

```bash
ffmpeg -c:v libvpx-vp9 -i out/drive.webm -frames:v 1 -pix_fmt rgba frame.png
```

The corner pixels must have alpha 0. The ProRes export prints `yuva444p12le` directly. Editors that
import neither format can use the chroma-key export (green or magenta background, `yuv420p`).

## Marker asset

`assets/grandeur-ig-marker-black-v2.png` is the user-confirmed top-view render with its white studio
background keyed out. Regenerate it after replacing the source image:

```bash
python3 tools/make_marker.py --source ../../downloads/grandeur-ig-marker-black-v2.png
```

The script flood-fills near-white pixels from the border only, so white highlights inside the car stay
opaque, then crops square with a small margin and feathers the edge by one pixel.

## Verification

- `npm test` — 22 tests: schema rejection, interpolation, short-arc heading, gap hold, normalized
  aspect, scene progress, and real pixel checks on a rendered frame (transparent corners, painted
  minimap, chroma fill).
- Render check: `docs/sample-overlay.webm` is a 30 s (1,800 frame) 1920×1080 clip at 60 fps; decoded
  with `-c:v libvpx-vp9` its frames have `alpha extrema (0, 255)` and all four corners at alpha 0.
  The 8 s pass used for the earlier check painted 13.6 % of pixels.
