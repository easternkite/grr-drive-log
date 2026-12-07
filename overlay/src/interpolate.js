/**
 * Track preparation and time interpolation.
 *
 * A 1 Hz GPS log played at 60 fps needs 59 interpolated frames between samples. Position is linear
 * between fixes (fine at driving speed), heading follows the short arc so a turn through north does
 * not spin the marker the wrong way, and a long gap (tunnel, lost fix) holds the car in place instead
 * of sliding it across the map.
 */

import { bearingDegrees, haversineMeters, lerpAngle, projectTrack } from './geo.js';
import { sessionDurationMs } from './schema.js';

export const DEFAULT_HOLD_GAP_MS = 5000;
const STATIONARY_METERS = 1.5;

/**
 * Precomputes everything that depends on the whole log: cumulative distance, per-sample heading,
 * projected points, and summary stats.
 */
export function createTrack(log, options = {}) {
  const samples = log.samples;
  const count = samples.length;
  const cumulative = new Float64Array(count);
  for (let i = 1; i < count; i += 1) {
    const a = samples[i - 1];
    const b = samples[i];
    cumulative[i] = cumulative[i - 1] + haversineMeters(a.lat, a.lon, b.lat, b.lon);
  }

  const bearings = new Float64Array(count);
  for (let i = 0; i < count; i += 1) {
    const sample = samples[i];
    if (sample.brg != null) {
      bearings[i] = sample.brg;
      continue;
    }
    const previous = samples[i - 1];
    const next = samples[i + 1];
    if (previous && haversineMeters(previous.lat, previous.lon, sample.lat, sample.lon) > STATIONARY_METERS) {
      bearings[i] = bearingDegrees(previous.lat, previous.lon, sample.lat, sample.lon);
    } else if (next && haversineMeters(sample.lat, sample.lon, next.lat, next.lon) > STATIONARY_METERS) {
      bearings[i] = bearingDegrees(sample.lat, sample.lon, next.lat, next.lon);
    } else {
      bearings[i] = i > 0 ? bearings[i - 1] : 0;
    }
  }

  let maxSpeedKph = 0;
  for (const sample of samples) {
    if (sample.kph != null && sample.kph > maxSpeedKph) maxSpeedKph = sample.kph;
  }

  const { points } = projectTrack(samples);
  return {
    log,
    samples,
    bearings,
    cumulative,
    points,
    durationMs: sessionDurationMs(log),
    totalMeters: count > 0 ? cumulative[count - 1] : 0,
    maxSpeedKph,
    holdGapMillis: options.holdGapMillis ?? DEFAULT_HOLD_GAP_MS,
  };
}

/** Index of the last sample at or before [timeMs]. */
export function indexAt(track, timeMs) {
  const { samples } = track;
  if (samples.length === 0) return -1;
  let low = 0;
  let high = samples.length - 1;
  let result = 0;
  while (low <= high) {
    const mid = (low + high) >> 1;
    if (samples[mid].t <= timeMs) {
      result = mid;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }
  return result;
}

const speedAt = (sample, fallback) => (sample.kph != null ? sample.kph : fallback);

/** Interpolates longitude along the short way around the antimeridian. */
export function lerpLongitude(from, to, ratio) {
  const delta = ((to - from + 540) % 360) - 180;
  return (((from + delta * ratio + 540) % 360) + 360) % 360 - 180;
}

/**
 * Interpolated state at [timeMs]. Time is clamped to the session, so scrubbing past the end holds
 * the final frame instead of throwing.
 */
export function sampleAt(track, timeMs, options = {}) {
  const { samples, bearings, cumulative } = track;
  if (samples.length === 0) {
    return {
      timeMs: 0,
      elapsedMs: 0,
      lat: 0,
      lon: 0,
      speedKph: 0,
      headingDeg: 0,
      distanceMeters: 0,
      gear: null,
      index: -1,
      held: false,
    };
  }
  const durationMs = track.durationMs;
  const clamped = Math.min(Math.max(timeMs, 0), durationMs);
  const index = indexAt(track, clamped);
  const current = samples[index];
  const next = samples[index + 1];

  if (!next) {
    return {
      timeMs: clamped,
      elapsedMs: clamped,
      lat: current.lat,
      lon: current.lon,
      speedKph: speedAt(current, 0),
      headingDeg: bearings[index],
      distanceMeters: cumulative[index],
      gear: current.gear ?? null,
      index,
      held: false,
    };
  }

  const span = next.t - current.t;
  const holdGapMillis = options.holdGapMillis ?? track.holdGapMillis;
  if (span <= 0) {
    return {
      timeMs: clamped,
      elapsedMs: clamped,
      lat: current.lat,
      lon: current.lon,
      speedKph: speedAt(current, 0),
      headingDeg: bearings[index],
      distanceMeters: cumulative[index],
      gear: current.gear ?? null,
      index,
      held: false,
    };
  }

  if (span > holdGapMillis) {
    // Long gap: keep the car where it was last seen until the next fix arrives.
    return {
      timeMs: clamped,
      elapsedMs: clamped,
      lat: current.lat,
      lon: current.lon,
      speedKph: 0,
      headingDeg: bearings[index],
      distanceMeters: cumulative[index],
      gear: current.gear ?? null,
      index,
      held: true,
    };
  }

  const ratio = Math.min(1, Math.max(0, (clamped - current.t) / span));
  const currentSpeed = speedAt(current, next.kph ?? 0);
  const nextSpeed = speedAt(next, currentSpeed);
  return {
    timeMs: clamped,
    elapsedMs: clamped,
    lat: current.lat + (next.lat - current.lat) * ratio,
    lon: lerpLongitude(current.lon, next.lon, ratio),
    speedKph: currentSpeed + (nextSpeed - currentSpeed) * ratio,
    headingDeg: lerpAngle(bearings[index], bearings[index + 1], ratio),
    distanceMeters: cumulative[index] + (cumulative[index + 1] - cumulative[index]) * ratio,
    // A gear is a discrete state: hold the current sample's gear across the span.
    gear: current.gear ?? next.gear ?? null,
    index,
    held: false,
  };
}
