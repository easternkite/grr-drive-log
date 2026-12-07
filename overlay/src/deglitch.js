/**
 * Repairs the two MDPS steering-angle read faults in a log recorded before the recorder cleaned
 * them, using exactly the rules of the Kotlin `SteeringAngleFilter` that the app now runs while
 * recording (`feature/recording/.../SteeringAngleFilter.kt`).
 *
 * The MDPS answer to `220101` is one little-endian signed int16 of `0.1°` counts assembled from two
 * CAN frames. When the high byte of that pair comes from a different frame the decoded angle jumps
 * by a whole `256` count step (`25.6°`) although the wheel barely moved, and a torn frame can also
 * decode to a physically impossible angle (one sample read `-487.4°` at 78.6 km/h). Both faults are
 * why a straight highway stretch can log `+24.4°`/`+49.8°` and why `glat`, which is derived from the
 * steering angle, shows an impossible `1.04 g` there. The angle itself is recorded in real degrees
 * at `0.1°` resolution — a log like that must be de-glitched, never rescaled.
 *
 * The rules, in the same order as the Kotlin filter:
 *
 * - **fold a tier step**: at or above `TIER_MIN_SPEED_KPH`, a candidate one (`MAX_SLOW_TIER_STEPS`)
 *   or, at and above `FAST_SPEED_KPH`, two (`MAX_FAST_TIER_STEPS`) `±25.6°` steps away from the
 *   trusted angle and within `TIER_TOLERANCE_DEG` of it once that step is removed is a torn byte
 *   pair, and the folded angle is used;
 * - **hold through an impossible jump**: a change faster than the speed allows
 *   (`FAST_MAX_RATE_DEG_PER_SEC` at or above `FAST_SPEED_KPH`, `SLOW_MAX_RATE_DEG_PER_SEC` below it)
 *   repeats the last trusted angle, and only a run of `MAX_CONSECUTIVE_REJECTS` re-anchors on the
 *   new value;
 * - **reset on a gap**: readings more than `GAP_RESET_MILLIS` apart are not compared, and below
 *   `TIER_MIN_SPEED_KPH` a real parking turn can move the wheel hundreds of degrees, so only the
 *   slow-speed rate limit applies there.
 */

import { lateralGFromSteering } from './gforce.js';

export const TIER_STEP_DEG = 25.6;
export const TIER_TOLERANCE_DEG = 3.0;
export const TIER_MIN_SPEED_KPH = 20.0;
export const FAST_SPEED_KPH = 40.0;
export const MAX_SLOW_TIER_STEPS = 1;
export const MAX_FAST_TIER_STEPS = 2;
export const SLOW_MAX_RATE_DEG_PER_SEC = 600.0;
export const FAST_MAX_RATE_DEG_PER_SEC = 60.0;
export const MAX_CONSECUTIVE_REJECTS = 3;
export const GAP_RESET_MILLIS = 5000;

export const ACCEPTED = 'accepted';
export const FOLDED = 'folded';
export const HELD = 'held';

const isFiniteNumber = (value) => typeof value === 'number' && Number.isFinite(value);

/** One pass of the clean-up over a stream of steering readings. */
export class SteeringDeglitcher {
  constructor(options = {}) {
    this.tierStepDeg = options.tierStepDeg ?? TIER_STEP_DEG;
    this.tierToleranceDeg = options.tierToleranceDeg ?? TIER_TOLERANCE_DEG;
    this.tierMinSpeedKph = options.tierMinSpeedKph ?? TIER_MIN_SPEED_KPH;
    this.fastSpeedKph = options.fastSpeedKph ?? FAST_SPEED_KPH;
    this.maxSlowTierSteps = options.maxSlowTierSteps ?? MAX_SLOW_TIER_STEPS;
    this.maxFastTierSteps = options.maxFastTierSteps ?? MAX_FAST_TIER_STEPS;
    this.fastMaxRateDegPerSec = options.fastMaxRateDegPerSec ?? FAST_MAX_RATE_DEG_PER_SEC;
    this.slowMaxRateDegPerSec = options.slowMaxRateDegPerSec ?? SLOW_MAX_RATE_DEG_PER_SEC;
    this.maxConsecutiveRejects = options.maxConsecutiveRejects ?? MAX_CONSECUTIVE_REJECTS;
    this.gapResetMillis = options.gapResetMillis ?? GAP_RESET_MILLIS;
    this.reset();
  }

  /** Clears the trusted angle for the start of a new session. */
  reset() {
    this.lastAcceptedDeg = null;
    this.lastReadingAtMillis = null;
    this.consecutiveRejects = 0;
    /** How the last [accept] call decided: `accepted`, `folded`, or `held`. */
    this.lastDecision = null;
  }

  /**
   * The angle to record for a reading of [rawDeg] taken at [atMillis] while the car did [speedKph].
   *
   * Returns `null` for a missing reading without touching the trusted angle; otherwise the raw
   * value, a tier-folded value, or the last trusted angle while an implausible jump is held.
   */
  accept(rawDeg, speedKph, atMillis) {
    this.lastDecision = null;
    if (!isFiniteNumber(rawDeg)) return null;
    const speed = isFiniteNumber(speedKph) ? speedKph : null;
    const base = this.lastAcceptedDeg;
    if (base === null) return this.#settle(rawDeg, atMillis, ACCEPTED);

    const gap = this.lastReadingAtMillis === null ? null : atMillis - this.lastReadingAtMillis;
    if (gap !== null && (gap <= 0 || gap > this.gapResetMillis)) {
      return this.#settle(rawDeg, atMillis, ACCEPTED);
    }

    if (speed !== null && speed >= this.tierMinSpeedKph) {
      const folded = this.#foldedTier(rawDeg, base, speed);
      if (folded !== null) return this.#settle(folded, atMillis, FOLDED);
    }

    const delta = rawDeg - base;
    const maxDelta = this.#maxRateDegPerSec(speed) * ((gap ?? 1000) / 1000);
    if (Math.abs(delta) <= maxDelta) return this.#settle(rawDeg, atMillis, ACCEPTED);

    if (this.consecutiveRejects >= this.maxConsecutiveRejects) {
      return this.#settle(rawDeg, atMillis, ACCEPTED);
    }
    this.consecutiveRejects += 1;
    // The hold keeps the trusted angle but not its clock: the next gap is measured from this
    // reading, so a rejected run cannot slowly become plausible just by lasting.
    this.lastReadingAtMillis = atMillis;
    this.lastDecision = HELD;
    return base;
  }

  #foldedTier(candidate, base, speedKph) {
    const steps = Math.round((candidate - base) / this.tierStepDeg);
    const limit = speedKph >= this.fastSpeedKph ? this.maxFastTierSteps : this.maxSlowTierSteps;
    if (steps === 0 || Math.abs(steps) > limit) return null;
    const folded = candidate - steps * this.tierStepDeg;
    return Math.abs(folded - base) <= this.tierToleranceDeg ? folded : null;
  }

  #maxRateDegPerSec(speedKph) {
    return speedKph !== null && speedKph >= this.fastSpeedKph
      ? this.fastMaxRateDegPerSec
      : this.slowMaxRateDegPerSec;
  }

  #settle(value, atMillis, decision) {
    this.lastAcceptedDeg = value;
    this.lastReadingAtMillis = atMillis;
    this.consecutiveRejects = 0;
    this.lastDecision = decision;
    return value;
  }
}

/** Rounds to the `0.1°` resolution the recorder writes, so a folded value stays on the grid. */
const toTenth = (value) => Math.round(value * 10) / 10;

/**
 * Returns a copy of [samples] with their `str` de-glitched, and with `glat` recomputed from the
 * cleaned angle wherever the steering changed.
 *
 * `glat` in these logs was derived from the same torn steering value (`v²·tan(str / 14.5) / L`), so
 * the impossible `1.04 g` on a straight highway is a consequence of the bad angle and cannot be
 * fixed on its own. A sample whose `str` comes back unchanged keeps its recorded `glat`, and a
 * sample without `str` is left exactly as it was: the tool never invents a channel.
 *
 * @param {Array<object>} samples
 * @param {{ recomputeG?: boolean }} [options]
 * @returns {{ samples: Array<object>, folded: number, held: number, gRecomputed: number }}
 */
export function deglitchSamples(samples, options = {}) {
  const recomputeG = options.recomputeG ?? true;
  const filter = new SteeringDeglitcher(options);
  const counts = { folded: 0, held: 0, gRecomputed: 0 };
  const cleaned = samples.map((sample) => {
    if (!isFiniteNumber(sample.str)) return sample;
    // The recorder ran the filter with the GPS speed and fell back to the OBD one, so match that.
    const speed = isFiniteNumber(sample.kph) ? sample.kph : sample.okph;
    const published = filter.accept(sample.str, speed, sample.t);
    if (!isFiniteNumber(published)) return sample;
    if (filter.lastDecision === FOLDED) counts.folded += 1;
    if (filter.lastDecision === HELD) counts.held += 1;

    const steering = toTenth(published);
    if (Math.abs(steering - sample.str) < 1e-9) return sample;

    const repaired = { ...sample, str: steering };
    if (recomputeG && isFiniteNumber(sample.glat) && isFiniteNumber(speed)) {
      const g = lateralGFromSteering(speed, steering);
      counts.gRecomputed += 1;
      if (g !== null) repaired.glat = Number(g.toFixed(3));
    }
    return repaired;
  });
  return { samples: cleaned, ...counts };
}
