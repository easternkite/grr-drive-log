/**
 * Track preparation and time interpolation.
 *
 * A 1 Hz GPS log played at 60 fps needs 59 interpolated frames between samples. Position is linear
 * between fixes (fine at driving speed), heading follows the short arc so a turn through north does
 * not spin the marker the wrong way, and a long gap (tunnel, lost fix) holds the car in place instead
 * of sliding it across the map.
 *
 * A coarse fix (`apx`) is the one exception on the position channels. The recorder keeps it so the
 * route does not tear, but its accuracy is measured in tens to hundreds of meters — a tunnel's
 * network fix can sit a block off the road. So a leg is measured only between trusted fixes: an
 * approximate point never adds distance, and the route carries its gap rather than a plausible-looking
 * detour. The bearing is never derived from a leg that touches one, either.
 *
 * The HUD channels are a different problem: interpolating the speed, the RPM or the brake between two
 * fixes a second apart is why a hard stop arrived half a beat late. When the log carries the high-rate
 * `motion` timeline, the entry in effect at the frame time supplies those channels (and the g values
 * derived from them), so the needle steps with the adapter's own readings. A stationary dropout entry
 * (`ohd`) also blocks interpolation, so a parked car's accelerator and RPM stay at the held zero
 * instead of ramping back to life on the way to the next moving fix.
 */

import { bearingDegrees, haversineMeters, lerpAngle, projectTrack } from './geo.js';
import { sessionDurationMs } from './schema.js';

export const DEFAULT_HOLD_GAP_MS = 5000;

/**
 * How long a timeline entry may stand in for a channel after it was measured.
 *
 * The timeline normally has a new entry every 150 ms, so this only matters when it stops: the adapter
 * went quiet while the car kept moving, and no hold was written (a hold would claim a stationary car).
 * Without the bound the last entry would hold the speed and the RPM for the rest of the drive — the
 * real 12/06 log slows 70 → 56 km/h inside an eight-second dropout, which the HUD would miss. A
 * stationary hold is re-stated once a second by the recorder, so a stop keeps its held values.
 */
export const MOTION_STALE_AFTER_MS = 2000;
const STATIONARY_METERS = 1.5;

/**
 * Precomputes everything that depends on the whole log: cumulative distance, per-sample heading,
 * projected points, and summary stats.
 */
export function createTrack(log, options = {}) {
  const samples = log.samples;
  const motion = Array.isArray(log.motion) ? log.motion : [];
  const count = samples.length;
  const approx = samples.map((sample) => sample.apx === true);
  const cumulative = new Float64Array(count);
  // Distance is measured between trusted fixes: a coarse point's own error would be added to every
  // leg it takes part in, and the recorder wrote it to keep the route continuous, not to move it.
  let lastTrusted = -1;
  for (let i = 0; i < count; i += 1) {
    if (approx[i]) {
      cumulative[i] = lastTrusted >= 0 ? cumulative[lastTrusted] : 0;
      continue;
    }
    if (lastTrusted >= 0) {
      const a = samples[lastTrusted];
      const b = samples[i];
      cumulative[i] = cumulative[lastTrusted] + haversineMeters(a.lat, a.lon, b.lat, b.lon);
    }
    lastTrusted = i;
  }

  const previousTrusted = new Int32Array(count).fill(-1);
  let seen = -1;
  for (let i = 0; i < count; i += 1) {
    if (!approx[i]) seen = i;
    previousTrusted[i] = seen;
  }
  const nextTrusted = new Int32Array(count).fill(-1);
  seen = -1;
  for (let i = count - 1; i >= 0; i -= 1) {
    if (!approx[i]) seen = i;
    nextTrusted[i] = seen;
  }

  const bearings = new Float64Array(count);
  for (let i = 0; i < count; i += 1) {
    const sample = samples[i];
    if (sample.brg != null) {
      bearings[i] = sample.brg;
      continue;
    }
    // A coarse fix says nothing about which way the car points: hold the last real heading.
    if (approx[i]) {
      bearings[i] = i > 0 ? bearings[i - 1] : 0;
      continue;
    }
    const previous = i > 0 && previousTrusted[i - 1] >= 0 ? samples[previousTrusted[i - 1]] : null;
    const next = i + 1 < count && nextTrusted[i + 1] >= 0 ? samples[nextTrusted[i + 1]] : null;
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
    motion,
    bearings,
    cumulative,
    points,
    approx,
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
 * The newest motion entry at or before [timeMs], or `null` when the timeline does not reach back that
 * far (or is absent).
 */
export function motionAt(motion, timeMs) {
  if (!motion || motion.length === 0) return null;
  let low = 0;
  let high = motion.length - 1;
  let result = -1;
  while (low <= high) {
    const mid = (low + high) >> 1;
    if (motion[mid].t <= timeMs) {
      result = mid;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }
  return result >= 0 ? motion[result] : null;
}

/**
 * Layers the high-rate timeline over one frame state: a channel the timeline carries wins over the
 * value interpolated between two fixes, and a channel it does not carry keeps what it had.
 *
 * An entry older than [MOTION_STALE_AFTER_MS] no longer speaks for the car: the timeline stopped
 * (the adapter went quiet while the car kept moving) and the frame keeps the interpolated value it
 * would have shown before the timeline existed.
 */
export function withMotion(track, state, timeMs) {
  const entry = motionAt(track.motion, timeMs);
  if (!entry) return state;
  if (timeMs - entry.t > MOTION_STALE_AFTER_MS) return state;
  return {
    ...state,
    speedKph: entry.okph != null ? entry.okph : state.speedKph,
    rpm: entry.rpm != null ? entry.rpm : state.rpm,
    steeringDeg: entry.str != null ? entry.str : state.steeringDeg,
    brakePercent: entry.brk != null ? entry.brk : state.brakePercent,
    accelPedalPercent: entry.apd != null ? entry.apd : state.accelPedalPercent,
    lateralG: entry.glat != null ? entry.glat : state.lateralG,
    longitudinalG: entry.glon != null ? entry.glon : state.longitudinalG,
    obdHold: entry.ohd === true,
  };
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
      gearSelector: null,
      rpm: null,
      steeringDeg: null,
      brakePercent: null,
      accelPedalPercent: null,
      lateralG: null,
      longitudinalG: null,
      obdHold: false,
      coarseFix: false,
      index: -1,
      held: false,
    };
  }
  const durationMs = track.durationMs;
  const clamped = Math.min(Math.max(timeMs, 0), durationMs);
  const index = indexAt(track, clamped);
  const current = samples[index];
  const next = samples[index + 1];

  const flat = (held) =>
    withMotion(
      track,
      {
        timeMs: clamped,
        elapsedMs: clamped,
        lat: current.lat,
        lon: current.lon,
        speedKph: speedAt(current, 0),
        headingDeg: bearings[index],
        distanceMeters: cumulative[index],
        gear: current.gear ?? null,
        gearSelector: current.gsel ?? null,
        rpm: current.rpm ?? null,
        steeringDeg: current.str ?? null,
        brakePercent: current.brk ?? null,
        accelPedalPercent: current.apd ?? null,
        lateralG: current.glat ?? null,
        longitudinalG: current.glon ?? null,
        obdHold: current.ohd === true,
        coarseFix: current.apx === true,
        index,
        held,
      },
      clamped,
    );

  if (!next) return flat(false);

  const span = next.t - current.t;
  const holdGapMillis = options.holdGapMillis ?? track.holdGapMillis;
  if (span <= 0) return flat(false);

  if (span > holdGapMillis) {
    // Long gap: keep the car where it was last seen until the next fix arrives, and show the stop the
    // HUD has always shown there rather than a speed nobody measured.
    return { ...flat(true), speedKph: 0 };
  }

  // A stationary dropout is a hold, not a ramp: interpolating across it lifted a parked car's
  // accelerator and RPM back to life on the way to the next moving value.
  if (current.ohd === true || next.ohd === true) return flat(false);

  const ratio = Math.min(1, Math.max(0, (clamped - current.t) / span));
  const currentSpeed = speedAt(current, next.kph ?? 0);
  const nextSpeed = speedAt(next, currentSpeed);
  return withMotion(
    track,
    {
      timeMs: clamped,
      elapsedMs: clamped,
      lat: current.lat + (next.lat - current.lat) * ratio,
      lon: lerpLongitude(current.lon, next.lon, ratio),
      speedKph: currentSpeed + (nextSpeed - currentSpeed) * ratio,
      headingDeg: lerpAngle(bearings[index], bearings[index + 1], ratio),
      distanceMeters: cumulative[index] + (cumulative[index + 1] - cumulative[index]) * ratio,
      // A gear is a discrete state: hold the current sample's gear across the span.
      gear: current.gear ?? next.gear ?? null,
      gearSelector: current.gsel ?? next.gsel ?? null,
      rpm: lerpNullable(current.rpm, next.rpm, ratio),
      steeringDeg: lerpNullable(current.str, next.str, ratio),
      brakePercent: lerpNullable(current.brk, next.brk, ratio),
      accelPedalPercent: lerpNullable(current.apd, next.apd, ratio),
      lateralG: lerpNullable(current.glat, next.glat, ratio),
      longitudinalG: lerpNullable(current.glon, next.glon, ratio),
      obdHold: false,
      // Once the frame moves off the fix toward a coarse one, its position is coarse too.
      coarseFix: current.apx === true || (ratio > 0 && next.apx === true),
      index,
      held: false,
    },
    clamped,
  );
}

/** Linear interpolation of two optional numbers: a missing endpoint holds the other one. */
function lerpNullable(from, to, ratio) {
  if (typeof from === 'number' && typeof to === 'number') return from + (to - from) * ratio;
  if (typeof from === 'number') return from;
  if (typeof to === 'number') return to;
  return null;
}
