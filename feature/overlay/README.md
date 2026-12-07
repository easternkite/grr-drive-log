# `:feature:overlay`

Compose Multiplatform drive-telemetry HUD components (`commonMain` for Android and JVM) paired with a
headless JVM Desktop renderer (`jvmMain`) that renders `DriveHudOverlay` on a transparent background
and pipes straight RGBA frames directly into `ffmpeg` Apple ProRes 4444 (`yuva444p10le`) with no
intermediate PNGs.

`feature/overlay/samples/sample-drive.json` is a 90-second, 1 Hz Grandeur IG drive session in Pangyo
(1.6 km curving loop with OBD-II RPM/throttle/coolant/load and steering/brake/accelerator telemetry)
used to preview the HUD and verify video output.

Layouts: `corner` (legacy cluster + route map), `bottom-strip` (single bottom bar), and `pods`
(research option A: instrument cluster bottom-left, 204 dp friction circle + load numbers + route
card bottom-right, steering wheel area untouched, no top-left wordmark so the windshield above the
pods stays clear, and the left pod ends tight under the speed/RPM arc with no footer line so the
pods cover as little of the road as possible). `pods` is authored in a 1920×1080 reference frame and
scaled with `HudReferenceFrame`, so the same flags work at 1080×608 or 720p.

Render a single transparent preview PNG at `t = 45 s`:

```bash
./gradlew --no-daemon :feature:overlay:renderOverlay \
  -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --preview-png /tmp/grr-overlay-preview.png --preview-time 45"
```

Route-card map backdrops (`--map-backdrop`):

| Value | What it does |
|---|---|
| `none` (default) | Keeps the 3×3 reference grid; no network at all. |
| `file` | Draws a local PNG (`--map-image <file.png>`) under the route. |
| `carto` | Fetches CARTO raster tiles for the card's projected box, stitches them into a card-sized PNG, and caches tiles + composite under `--map-cache` (default `~/Library/Caches/GRR/hud-map`). |
| `mapbox` | High-zoom chase camera by default: fetches one Mapbox Static Images tile per camera cell the drive passes (640×640 CSS at `@2x`, `dark-v11` by default, about 1.2 km of map), caches each under `--map-cache`, and crops it around the car on every frame. `--map-camera fit` asks for one image of the whole route instead. |

Both providers need an API key: `--map-key <key>` or the `GRR_MAP_KEY` environment variable.
`--map-style` defaults to `dark_all` for CARTO and `dark-v11` for Mapbox (`owner/style` also works);
`--map-zoom auto|<12..17>` and `--map-supersample 1|2` control CARTO resolution, and `--map-zoom`
picks the follow camera's tile zoom (default 15). Without a key, on a request failure, or when the
provider answers with its `API KEY REQUIRED` placeholder, the loader logs one line and the card
falls back to the grid — a render never fails because of the map.

Fit mode fetches the box `RouteProjection` stretches over the card (`backdropBox()`), so the track
and the roads under it use one transform; a box that would need more than 16 tiles at an automatic
zoom steps one level down before the grid fallback.

The follow camera is the default route card, and it is what makes street and district names legible:
the card shows `--map-view` metres across (default 400 m) centred on the car, always north up, with
only the road still ahead of it drawn in bright cyan — the travelled road is erased, not dimmed. The
car marker is 34 % of the card (68 dp on the 200 dp pod card) and is the only thing that turns with
the bearing. Tiles are fetched once per camera cell for the render window only (a still preview
fetches just the cells around its timestamp) and read from disk on the next run, so a frame never
calls the API and the monthly allowance is not spent per frame.

```bash
./gradlew --no-daemon :feature:overlay:renderOverlay \
  -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --preview-png /tmp/grr-pods.png --preview-time 58 --layout pods"
./gradlew --no-daemon :feature:overlay:renderOverlay \
  -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --preview-png /tmp/grr-pods-map.png --preview-time 58 --layout pods --map-backdrop carto"
./gradlew --no-daemon :feature:overlay:renderOverlay \
  -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --preview-png /tmp/grr-pods-mapbox.png --preview-time 58 --layout pods --map-backdrop mapbox"
```

The route card's live-position marker is a top-down Grandeur IG (`src/commonMain/resources/grr/poi/grandeur-ig-marker.png`,
white backdrop removed with a border-connected flood fill), rotated clockwise by the frame's bearing
with north up — the map itself never rotates; a log without a heading falls back to the bearing of
the segment under the marker, and a missing image falls back to the plain dot.

The sample log carries `glat`/`glon` (derived load transfer) so the G widget shows a real trail:
`node overlay/tools/make-sample-log.mjs --out overlay/samples/sample-drive.json` regenerates the JS
overlay sample (the generator resolves its default path against the working directory), and
`node overlay/tools/add-g-load.mjs --in feature/overlay/samples/sample-drive.json` fills the keys
into an existing log in place.

Stream a 1-second 60 fps ProRes 4444 alpha overlay clip (`t = 44..45 s`):

```bash
./gradlew --no-daemon :feature:overlay:renderOverlay \
  -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --out /tmp/grr-overlay-1s.mov --start 44 --end 45 --fps 60"
```
