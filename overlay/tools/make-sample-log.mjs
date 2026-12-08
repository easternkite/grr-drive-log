#!/usr/bin/env node
/**
 * Builds a deterministic sample drive log for the renderer, the tests, and the preview.
 *
 * The route follows a plausible riverside drive in Seoul (Yeouido toward Hannam Bridge) with two
 * traffic-light stops, so the sample exercises acceleration, cornering, and a stationary marker.
 *
 *   node tools/make-sample-log.mjs [--out samples/sample-drive.json]
 */

import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { EARTH_RADIUS_METERS, seededRandom } from '../src/geo.js';
import { formatDistance } from '../src/format.js';
import { createTrack } from '../src/interpolate.js';
import { deriveLoadTransfer } from '../src/gforce.js';

const DEG = Math.PI / 180;

const WAYPOINTS = [
  [37.5205, 126.917],
  [37.526, 126.924],
  [37.531, 126.933],
  [37.5345, 126.944],
  [37.537, 126.955],
  [37.539, 126.966],
  [37.535, 126.975],
  [37.531, 126.984],
  [37.528, 126.993],
  [37.525, 127.002],
];

/** Catmull-Rom through the waypoints, sampled every ~2 m, in local meters. */
function buildPath() {
  const origin = { lat: WAYPOINTS[0][0], lon: WAYPOINTS[0][1] };
  const metersPerDegLat = EARTH_RADIUS_METERS * DEG;
  const metersPerDegLon = metersPerDegLat * Math.cos(origin.lat * DEG);
  const toMeters = ([lat, lon]) => ({
    x: (lon - origin.lon) * metersPerDegLon,
    y: -(lat - origin.lat) * metersPerDegLat,
  });
  const controls = WAYPOINTS.map(toMeters);
  const path = [];
  for (let i = 0; i < controls.length - 1; i += 1) {
    const p0 = controls[Math.max(0, i - 1)];
    const p1 = controls[i];
    const p2 = controls[i + 1];
    const p3 = controls[Math.min(controls.length - 1, i + 2)];
    const segmentMeters = Math.hypot(p2.x - p1.x, p2.y - p1.y);
    const steps = Math.max(8, Math.round(segmentMeters / 2));
    for (let step = 0; step < steps; step += 1) {
      const t = step / steps;
      const t2 = t * t;
      const t3 = t2 * t;
      const x =
        0.5 *
        (2 * p1.x + (-p0.x + p2.x) * t + (2 * p0.x - 5 * p1.x + 4 * p2.x - p3.x) * t2 +
          (-p0.x + 3 * p1.x - 3 * p2.x + p3.x) * t3);
      const y =
        0.5 *
        (2 * p1.y + (-p0.y + p2.y) * t + (2 * p0.y - 5 * p1.y + 4 * p2.y - p3.y) * t2 +
          (-p0.y + 3 * p1.y - 3 * p2.y + p3.y) * t3);
      path.push({ x, y });
    }
  }
  const last = controls[controls.length - 1];
  path.push(last);
  path.origin = origin;
  path.metersPerDegLat = metersPerDegLat;
  path.metersPerDegLon = metersPerDegLon;
  return path;
}

function pathLength(path) {
  let total = 0;
  for (let i = 1; i < path.length; i += 1) {
    total += Math.hypot(path[i].x - path[i - 1].x, path[i].y - path[i - 1].y);
  }
  return total;
}

function pointAtDistance(path, distance) {
  let remaining = distance;
  for (let i = 1; i < path.length; i += 1) {
    const a = path[i - 1];
    const b = path[i];
    const segment = Math.hypot(b.x - a.x, b.y - a.y);
    if (remaining <= segment) {
      const ratio = segment === 0 ? 0 : remaining / segment;
      return {
        x: a.x + (b.x - a.x) * ratio,
        y: a.y + (b.y - a.y) * ratio,
        heading: (Math.atan2(b.x - a.x, -(b.y - a.y)) / DEG + 360) % 360,
      };
    }
    remaining -= segment;
  }
  const last = path[path.length - 1];
  const previous = path[path.length - 2] ?? last;
  return {
    x: last.x,
    y: last.y,
    heading: (Math.atan2(last.x - previous.x, -(last.y - previous.y)) / DEG + 360) % 360,
  };
}

function buildSamples() {
  const path = buildPath();
  const total = pathLength(path);
  const random = seededRandom(20261202);
  const samples = [];
  const startedAtMillis = Date.UTC(2026, 11, 2, 5, 30, 0);

  let distance = 0;
  let speedMps = 0;
  let seconds = 0;
  const stopCenters = [170, 395];
  let altitude = 38;

  while (distance < total - 5) {
    const nearStop = stopCenters.some((center) => Math.abs(seconds - center) < 22);
    const targetKph = nearStop ? 0 : 58 + 18 * Math.sin(seconds / 45);
    const targetMps = targetKph / 3.6;
    const accelerating = targetMps > speedMps;
    const accel = accelerating ? 1.35 : -2.6;
    speedMps = Math.max(0, speedMps + accel);
    // Only trim acceleration overshoot, and decide from the pre-update comparison: after the
    // update speedMps is already past the target, so a post-update check can never cap it. Capping
    // against a lower target would snap the car from cruising speed to a standstill in one sample
    // (a ~1.5 g wall-stop the G trail would show).
    if (accelerating) speedMps = Math.min(speedMps, targetMps + 0.4);

    const position = pointAtDistance(path, distance);
    const lat = path.origin.lat - position.y / path.metersPerDegLat + (random() - 0.5) * 0.000014;
    const lon = path.origin.lon + position.x / path.metersPerDegLon + (random() - 0.5) * 0.000018;
    altitude += (random() - 0.5) * 0.4;

    samples.push({
      t: seconds * 1000,
      lat: Number(lat.toFixed(7)),
      lon: Number(lon.toFixed(7)),
      kph: Number(Math.max(0, speedMps * 3.6 + (random() - 0.5) * 0.8).toFixed(1)),
      brg: Number(((position.heading + (random() - 0.5) * 1.6 + 360) % 360).toFixed(1)),
      alt: Number(altitude.toFixed(1)),
      acc: Number((2.5 + random() * 3).toFixed(1)),
    });

    distance += speedMps;
    seconds += 1;
    if (seconds > 1800) break;
  }

  const last = samples[samples.length - 1];
  const derived = deriveLoadTransfer(samples);
  return {
    schemaVersion: 1,
    session: {
      id: '20261202T053000-7c1a',
      startedAtMillis,
      endedAtMillis: startedAtMillis + last.t + 1000,
      vehicle: { name: 'Grandeur IG', markerAsset: 'grandeur-ig-marker-black-v2.png' },
      trigger: { kind: 'car_bluetooth', deviceName: 'GRANDEUR', deviceAddress: 'A4:50:46:1C:2B:90' },
      appVersion: '1.0.0',
    },
    // The overlay's G widget reads glat/glon; derive them the way the recorder does.
    samples: derived,
    // The recorder writes one motion entry per adapter reading (5 Hz and up); the sample drive stands
    // in with a 5 Hz timeline, so the preview and the tests exercise the high-rate path as well.
    motion: buildMotion(derived),
  };
}

/** A 5 Hz speed timeline interpolated from the one-second fixes. */
function buildMotion(samples) {
  const motion = [];
  const stepMillis = 200;
  const endMillis = samples[samples.length - 1].t;
  let index = 0;
  for (let t = 0; t <= endMillis; t += stepMillis) {
    while (index + 1 < samples.length && samples[index + 1].t <= t) index += 1;
    const current = samples[index];
    const next = samples[index + 1];
    const ratio = next ? (t - current.t) / (next.t - current.t) : 0;
    const nextKph = next ? next.kph : current.kph;
    const speed = current.kph + (nextKph - current.kph) * ratio;
    motion.push({ t, okph: Number(speed.toFixed(1)) });
  }
  return motion;
}

function main() {
  const outIndex = process.argv.indexOf('--out');
  const target = resolve(outIndex >= 0 ? process.argv[outIndex + 1] : 'samples/sample-drive.json');
  const log = buildSamples();
  mkdirSync(dirname(target), { recursive: true });
  writeFileSync(target, JSON.stringify(log));
  const track = createTrack(log);
  const seconds = Math.round(track.durationMs / 1000);
  console.log(
    `wrote ${target}: ${track.samples.length} samples, ${seconds}s, ${formatDistance(track.totalMeters)}, ` +
      `max ${track.maxSpeedKph.toFixed(0)} km/h, ${(JSON.stringify(log).length / 1024).toFixed(0)} KiB`,
  );
}

main();
