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

# Clean the torn MDPS steering angle out of a log recorded before the recorder did it
node tools/deglitch-steering.mjs --in samples/drive.json --out out/drive-clean.json
```

Options: `--log --out --fps --width --height --from --to --chroma none|green|magenta --crf
--vp9-speed --still --still-out --format webm|prores --no-card --marker`.

### De-glitching an old log

The MDPS `220101` answer is a `0.1°` int16 assembled from two CAN frames, so a torn pair adds a
`256`-count (`25.6°`) step and a torn frame can decode to an impossible angle (`-487.4°` at
78.6 km/h). `tools/deglitch-steering.mjs` folds those steps and holds through the spikes with the
same rules as the recorder's `SteeringAngleFilter`, and recomputes `glat` from the cleaned angle
because that channel was derived from the same reading. The angle is already in degrees: never
rescale the channel — dividing it by ten renders a real `±490°` parking turn as `±49°`.

A fold keeps the angle it trusts, so it is only as good as that angle: one adopted while parking can
be a torn pair itself, and at 20–60 km/h every honest reading a tier away from it would fold back
onto it for as long as the drive lasts. Both filters therefore compare the last few readings with
the receiver's course (`brg`, which is not derived from the steering angle) and **release** a fold
that contradicts it. The window is the newest fixes covering at least 2000 ms — kept by coverage, so
the recorder's 500 ms cadence still reaches it — and the reading being released has to fit the
course change it produced, so an older stretch of honest readings cannot admit a new torn one. A
log without a course is cleaned exactly as before.

A release needs a couple of seconds of course, so the first reading or two of a stale stretch is
already folded by the time the evidence arrives (the 12/06 log publishes `-1.1°` as `-26.7°` for one
second at 24 km/h). The app cannot go back over a sample it has written; this tool can, so it
rewrites the folds the release proves wrong and reports them as `corrected`. That is the only
difference from the live filter — the rules are the same.

```bash
node tools/deglitch-steering.mjs --in grr-drive-20261206T063354-c4a5.json --out clean.json
# wrote clean.json: 1256 samples, 1255 with str, 293 tier step(s) folded, 2 spike(s) held, 7 fold(s) released by the course, 3 corrected, ...
```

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

- `npm test` — 23 tests: schema rejection, interpolation, short-arc heading, gap hold, normalized
  aspect, scene progress, and real pixel checks on a rendered frame (transparent corners, painted
  minimap, chroma fill).
- Render check: `docs/sample-overlay.webm` is a 30 s (1,800 frame) 1920×1080 clip at 60 fps; decoded
  with `-c:v libvpx-vp9` its frames have `alpha extrema (0, 255)` and all four corners at alpha 0.
  The 8 s pass used for the earlier check painted 13.6 % of pixels.
