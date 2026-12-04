# `:feature:overlay`

Compose Multiplatform drive-telemetry HUD components (`commonMain` for Android and JVM) paired with a
headless JVM Desktop renderer (`jvmMain`) that renders `DriveHudOverlay` on a transparent background
and pipes straight RGBA frames directly into `ffmpeg` Apple ProRes 4444 (`yuva444p10le`) with no
intermediate PNGs.

`feature/overlay/samples/sample-drive.json` is a 90-second, 1 Hz Grandeur IG drive session in Pangyo
(1.6 km curving loop with OBD-II RPM/throttle/coolant/load and steering/brake/accelerator telemetry)
used to preview the HUD and verify video output.

Render a single transparent preview PNG at `t = 45 s`:

```bash
./gradlew --no-daemon :feature:overlay:renderOverlay \
  -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --preview-png /tmp/grr-overlay-preview.png --preview-time 45"
```

Stream a 1-second 60 fps ProRes 4444 alpha overlay clip (`t = 44..45 s`):

```bash
./gradlew --no-daemon :feature:overlay:renderOverlay \
  -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --out /tmp/grr-overlay-1s.mov --start 44 --end 45 --fps 60"
```
