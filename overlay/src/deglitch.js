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
 *
 * A fold assumes the trusted angle is right and the candidate is torn, and at 20–60 km/h that
 * assumption can be inverted: an angle adopted while parking can itself be a torn pair, and every
 * honest reading a tier away from it then folds back onto it, which is a state the rules above have
 * no way out of (a folded reading counts as settled, so the reject counter never runs). The
 * steering channel alone cannot tell the two apart — a torn pair can hold for tens of seconds just
 * as a stale angle can — so the fix reads the one channel in a log that is not derived from the
 * steering angle: the receiver's course. Over the last few fixes each reading predicts a heading
 * change, and the fold is **released** when the course fits the raw reading far better than the
 * folded one (see [COURSE_MIN_MISMATCH_DEG] and [COURSE_IMPROVEMENT_RATIO]). A log without a course
 * keeps the rules exactly as they were.
 *
 * A release can only be decided once the evidence covers a couple of seconds, so by then the filter
 * has already published a folded angle for the first reading or two — `2026-12-06` shows a `-0.4°`
 * wheel published as `-26°` for one second at 24 km/h, and `25.9°` as `51.5°` at 26 km/h. The
 * app cannot go back: it has written the sample. This tool can, so [deglitchSamples] rewrites the
 * folds in the released window to their raw readings (reported as `corrected`). That is the whole
 * difference from the live filter; the rules themselves are the same.
 */

import {
  DEFAULT_STEERING_RATIO,
  DEFAULT_WHEELBASE_METERS,
  lateralGFromSteering,
} from './gforce.js';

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
/** Fixes the course guard compares each fold against. */
export const COURSE_WINDOW_SAMPLES = 3;
/** Most fixes the guard retains, so even a burst denser than the recorder's floor stays bounded. */
export const COURSE_MAX_SAMPLES = 16;
/** The window must cover at least this much time before the course can reject a fold. */
export const COURSE_MIN_SPAN_MILLIS = 2000;
/** How far the folded trajectory may miss the recorded heading before the course is heard. */
export const COURSE_MIN_MISMATCH_DEG = 8.0;
/** The raw reading must explain the recorded heading at least this much better than the fold. */
export const COURSE_IMPROVEMENT_RATIO = 0.7;

export const ACCEPTED = 'accepted';
export const FOLDED = 'folded';
export const HELD = 'held';
export const RELEASED = 'released';

const isFiniteNumber = (value) => typeof value === 'number' && Number.isFinite(value);

const sum = (values) => values.reduce((total, value) => total + value, 0);

const DEG_PER_RAD = 180 / Math.PI;

/** How far the car turns, in degrees, while the wheel holds [steeringDeg] for [elapsedMs]. */
function headingChangeDeg(steeringDeg, speedKph, elapsedMs) {
  const speed = Math.max(0, speedKph) / 3.6;
  const roadWheel = (steeringDeg / DEFAULT_STEERING_RATIO) / DEG_PER_RAD;
  return ((speed * Math.tan(roadWheel)) / DEFAULT_WHEELBASE_METERS) * (elapsedMs / 1000) * DEG_PER_RAD;
}

const shortestTurnDeg = (fromDeg, toDeg) => {
  const delta = ((toDeg - fromDeg + 540) % 360) - 180;
  return delta === -180 ? 180 : delta;
};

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
    this.courseWindowSamples = options.courseWindowSamples ?? COURSE_WINDOW_SAMPLES;
    this.courseMaxSamples = options.courseMaxSamples ?? COURSE_MAX_SAMPLES;
    this.courseMinSpanMillis = options.courseMinSpanMillis ?? COURSE_MIN_SPAN_MILLIS;
    this.courseMinMismatchDeg = options.courseMinMismatchDeg ?? COURSE_MIN_MISMATCH_DEG;
    this.courseImprovementRatio = options.courseImprovementRatio ?? COURSE_IMPROVEMENT_RATIO;
    this.reset();
  }

  /** Clears the trusted angle for the start of a new session. */
  reset() {
    this.lastAcceptedDeg = null;
    this.lastReadingAtMillis = null;
    this.consecutiveRejects = 0;
    this.courseWindow = [];
    /** How the last [accept] call decided: `accepted`, `folded`, `held`, or `released`. */
    this.lastDecision = null;
    /**
     * On a release, the folded fixes of the window the release proves wrong, oldest first, as
     * `{ atMillis, rawDeg }`. They are reported once, so a later release cannot apply them twice.
     */
    this.lastCorrections = [];
  }

  /**
   * The angle to record for a reading of [rawDeg] taken at [atMillis] while the car did [speedKph]
   * and, when the receiver reported one, was heading [courseDeg].
   *
   * Returns `null` for a missing reading without touching the trusted angle; otherwise the raw
   * value, a tier-folded value, or the last trusted angle while an implausible jump is held.
   */
  accept(rawDeg, speedKph, atMillis, courseDeg = null) {
    this.lastDecision = null;
    this.lastCorrections = [];
    if (!isFiniteNumber(rawDeg)) return null;
    const speed = isFiniteNumber(speedKph) ? speedKph : null;
    const course = isFiniteNumber(courseDeg) ? courseDeg : null;
    const base = this.lastAcceptedDeg;
    if (base === null) return this.#settle(rawDeg, atMillis, ACCEPTED, course, rawDeg, speed);

    const gap = this.lastReadingAtMillis === null ? null : atMillis - this.lastReadingAtMillis;
    if (gap !== null && (gap <= 0 || gap > this.gapResetMillis)) {
      this.courseWindow = [];
      return this.#settle(rawDeg, atMillis, ACCEPTED, course, rawDeg, speed);
    }

    if (speed !== null && speed >= this.tierMinSpeedKph) {
      const folded = this.#foldedTier(rawDeg, base, speed);
      if (folded !== null) {
        // A fold keeps the trusted angle: only the course can say that angle is the stale one.
        const released = this.#courseRejectsFold(folded, rawDeg, speed, atMillis, course);
        if (released) this.lastCorrections = this.#staleFolds();
        return this.#settle(released ? rawDeg : folded, atMillis, released ? RELEASED : FOLDED, course, rawDeg, speed);
      }
    }

    const delta = rawDeg - base;
    const maxDelta = this.#maxRateDegPerSec(speed) * ((gap ?? 1000) / 1000);
    if (Math.abs(delta) <= maxDelta) return this.#settle(rawDeg, atMillis, ACCEPTED, course, rawDeg, speed);

    if (this.consecutiveRejects >= this.maxConsecutiveRejects) {
      return this.#settle(rawDeg, atMillis, ACCEPTED, course, rawDeg, speed);
    }
    this.consecutiveRejects += 1;
    // The hold keeps the trusted angle but not its clock: the next gap is measured from this
    // reading, so a rejected run cannot slowly become plausible just by lasting.
    this.lastReadingAtMillis = atMillis;
    this.lastDecision = HELD;
    this.#rememberFix(atMillis, course, base, rawDeg, speed);
    return base;
  }

  /**
   * The window's folds onto the angle a release has just proven stale, and the window entries are
   * updated to the readings they should have published: a release says the trusted angle was the
   * torn value, so every reading folded onto it in that window was honest.
   *
   * Each fix is reported once. `publishedDeg` moves to the raw reading too, so the next verdict
   * scores the window against what the log now says.
   */
  #staleFolds() {
    const corrections = [];
    for (const fix of this.courseWindow) {
      if (!fix.folded) continue;
      fix.folded = false;
      corrections.push({ atMillis: fix.atMillis, rawDeg: fix.rawDeg });
      fix.publishedDeg = fix.rawDeg;
    }
    return corrections;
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

  /**
   * True when the recorded course fits the raw reading much better than the folded one, i.e. the
   * trusted angle this fold protects is the stale value and the reading is honest.
   *
   * Both hypotheses are scored by how much heading they would have made the car turn over the last
   * few fixes, against the course the receiver recorded over the same fixes. The check abstains
   * (and the fold stands) when the log carries no course or the window is too short to tell.
   */
  #courseRejectsFold(folded, rawDeg, speedKph, atMillis, courseDeg) {
    const nodes = this.#evidenceWindow({ atMillis, courseDeg, speedKph });
    if (nodes === null) return false;
    const candidate = nodes.length - 1;
    const published = this.#courseErrors(nodes, (index) =>
      index === candidate ? folded : nodes[index].publishedDeg,
    );
    const raw = this.#courseErrors(nodes, (index) =>
      index === candidate ? rawDeg : nodes[index].rawDeg,
    );
    if (published === null || raw === null) return false;
    const publishedTotal = sum(published);
    const rawTotal = sum(raw);
    // The window total keeps a single noisy course step from deciding on its own, but a window of
    // honest readings must not admit a new torn one either: the candidate's own segment has to
    // support its release, so a reading a different tier away cannot ride on earlier evidence.
    return (
      publishedTotal >= this.courseMinMismatchDeg &&
      rawTotal <= publishedTotal * this.courseImprovementRatio &&
      raw[candidate] <= published[candidate] * this.courseImprovementRatio
    );
  }

  /**
   * The recent fixes the course is read over, oldest first and ending with [candidate], or `null`
   * when they do not reach [courseMinSpanMillis].
   *
   * The history is kept by elapsed coverage, not by a count: three fixes 500 ms apart span only
   * 1500 ms, which would abstain for a whole drive at the recorder's 500 ms sampling floor, while a
   * longer history would let old readings outvote the candidate. So a fix older than the newest
   * courseWindowSamples is kept only while the rest still covers the minimum span.
   */
  #evidenceWindow(candidate) {
    if (this.courseWindow.length < this.courseWindowSamples) return null;
    const fixes = [...this.courseWindow, candidate];
    const latest = fixes.at(-1).atMillis;
    let start = 0;
    while (
      fixes.length - start - 1 > this.courseWindowSamples &&
      latest - fixes[start + 1].atMillis >= this.courseMinSpanMillis
    ) {
      start += 1;
    }
    const nodes = fixes.slice(start);
    if (nodes.at(-1).atMillis - nodes[0].atMillis < this.courseMinSpanMillis) return null;
    return nodes;
  }

  /**
   * Heading error, in degrees, of one hypothesis against the course over [nodes], one entry per
   * interval and index `0` unused.
   *
   * Each interval is scored with the reading in effect over it, which is the later of its two fixes:
   * the move from one fix to the next is what that reading produced, so the candidate's own segment
   * is scored with the value being released instead of the reading before it.
   */
  #courseErrors(nodes, heldAt) {
    const errors = nodes.map(() => 0);
    for (let index = 1; index < nodes.length; index += 1) {
      const before = nodes[index - 1];
      const after = nodes[index];
      const held = heldAt(index);
      if (!isFiniteNumber(held) || !isFiniteNumber(before.courseDeg) || !isFiniteNumber(after.courseDeg)) {
        return null;
      }
      if (!isFiniteNumber(before.speedKph)) return null;
      const elapsed = after.atMillis - before.atMillis;
      if (!(elapsed > 0)) return null;
      const turned = shortestTurnDeg(before.courseDeg, after.courseDeg);
      errors[index] = Math.abs(turned - headingChangeDeg(held, before.speedKph, elapsed));
    }
    return errors;
  }

  #rememberFix(atMillis, courseDeg, publishedDeg, rawDeg, speedKph, folded = false) {
    if (!isFiniteNumber(courseDeg)) return;
    this.courseWindow.push({ atMillis, courseDeg, publishedDeg, rawDeg, speedKph, folded });
    // Hold the newest fixes until they cover the minimum span, so a 500 ms cadence reaches the
    // 2000 ms the guard needs; the cap keeps a burst of denser fixes than the recorder produces bounded.
    const latest = this.courseWindow.at(-1).atMillis;
    while (this.courseWindow.length > 2 && latest - this.courseWindow[1].atMillis >= this.courseMinSpanMillis) {
      this.courseWindow.shift();
    }
    while (this.courseWindow.length > this.courseMaxSamples) this.courseWindow.shift();
  }

  #settle(value, atMillis, decision, courseDeg = null, rawDeg = null, speedKph = null) {
    this.lastAcceptedDeg = value;
    this.lastReadingAtMillis = atMillis;
    this.consecutiveRejects = 0;
    this.lastDecision = decision;
    this.#rememberFix(atMillis, courseDeg, value, rawDeg, speedKph, decision === FOLDED);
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
 * A release proves the folds before it wrong, and those samples have already been written: this pass
 * rewrites them to their raw readings and counts them as `corrected`, so the seconds a stale angle
 * held before the course could outvote it are repaired rather than left in the video.
 *
 * @param {Array<object>} samples
 * @param {{ recomputeG?: boolean }} [options]
 * @returns {{ samples: Array<object>, folded: number, held: number, released: number, corrected: number, gRecomputed: number }}
 */
export function deglitchSamples(samples, options = {}) {
  const recomputeG = options.recomputeG ?? true;
  const filter = new SteeringDeglitcher(options);
  const counts = { folded: 0, held: 0, released: 0, corrected: 0, gRecomputed: 0 };
  const cleaned = new Array(samples.length);
  // A release names the fixes it overturns by their clock; this is how they map back to the output.
  const indexByMillis = new Map();

  const publish = (index, sample, published) => {
    const speed = isFiniteNumber(sample.kph) ? sample.kph : sample.okph;
    const steering = toTenth(published);
    if (Math.abs(steering - sample.str) < 1e-9) {
      cleaned[index] = sample;
      return;
    }
    const repaired = { ...sample, str: steering };
    if (recomputeG && isFiniteNumber(sample.glat) && isFiniteNumber(speed)) {
      const g = lateralGFromSteering(speed, steering);
      counts.gRecomputed += 1;
      if (g !== null) repaired.glat = Number(g.toFixed(3));
    }
    cleaned[index] = repaired;
  };

  samples.forEach((sample, index) => {
    if (!isFiniteNumber(sample.str)) {
      cleaned[index] = sample;
      return;
    }
    indexByMillis.set(sample.t, index);
    // The recorder ran the filter with the GPS speed and fell back to the OBD one, so match that,
    // and with the course, which is what tells a stale trusted angle from a torn reading.
    const speed = isFiniteNumber(sample.kph) ? sample.kph : sample.okph;
    const published = filter.accept(sample.str, speed, sample.t, sample.brg);
    if (!isFiniteNumber(published)) {
      cleaned[index] = sample;
      return;
    }
    if (filter.lastDecision === FOLDED) counts.folded += 1;
    if (filter.lastDecision === HELD) counts.held += 1;
    if (filter.lastDecision === RELEASED) {
      counts.released += 1;
      for (const fix of filter.lastCorrections) {
        const target = indexByMillis.get(fix.atMillis);
        if (target === undefined) continue;
        counts.folded -= 1;
        counts.corrected += 1;
        publish(target, samples[target], fix.rawDeg);
      }
    }
    publish(index, sample, published);
  });
  return { samples: cleaned, ...counts };
}
