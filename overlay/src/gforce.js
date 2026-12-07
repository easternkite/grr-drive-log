/**
 * Load-transfer derivation shared by the sample generator and the `add-g-load` tool.
 *
 * The Kotlin recorder writes two optional keys per sample: `glat` (lateral, positive in a right-hand
 * turn) and `glon` (longitudinal, positive while accelerating). The app derives them from the speed
 * and the steering angle (`core/GForce.kt`); a log without a steering channel but with a course can
 * derive the lateral term from the yaw rate instead. Both paths clamp to ±1.5 g, matching
 * `GForceEstimator.MAX_G` and the codec's ±2 g validation window.
 */

export const STANDARD_GRAVITY = 9.80665;
export const DEFAULT_WHEELBASE_METERS = 2.845;
export const DEFAULT_STEERING_RATIO = 14.5;
export const MAX_G = 1.5;

const DEG_PER_RAD = 180 / Math.PI;
const MIN_STEP_MS = 150;
const MAX_GAP_MS = 3000;

const clampG = (value) => Math.max(-MAX_G, Math.min(MAX_G, value));
const isFiniteNumber = (value) => typeof value === 'number' && Number.isFinite(value);

const effectiveSpeed = (sample) => {
  const speed = isFiniteNumber(sample.okph) ? sample.okph : sample.kph;
  return isFiniteNumber(speed) && speed >= 0 ? speed : null;
};

/**
 * Cornering load from a steering-wheel angle: road-wheel angle = steering / ratio, turn radius =
 * wheelbase / tan(angle), and `v² / R` is the lateral acceleration.
 *
 * @returns {number|null} g, or null when either input is missing.
 */
export function lateralGFromSteering(speedKph, steeringDeg) {
  if (!isFiniteNumber(speedKph) || !isFiniteNumber(steeringDeg)) return null;
  const speed = Math.max(0, speedKph) / 3.6;
  if (speed < 0.5) return 0;
  const roadWheel = (steeringDeg / DEFAULT_STEERING_RATIO) * (Math.PI / 180);
  if (Math.abs(roadWheel) < 0.002) return 0;
  const lateral = (speed * speed * Math.tan(roadWheel)) / (DEFAULT_WHEELBASE_METERS * STANDARD_GRAVITY);
  return clampG(lateral);
}

/** Shortest signed difference between two bearings, in degrees (-180, 180]. */
export function bearingDeltaDegrees(fromDeg, toDeg) {
  let delta = ((toDeg - fromDeg + 540) % 360) - 180;
  if (delta === -180) delta = 180;
  return delta;
}

/**
 * Lateral load from the course change between two fixes: `a = v · ω` with `ω = Δbearing / Δt`.
 * Positive when the courses turn right (clockwise), the same sign as the steering path.
 */
export function lateralGFromBearing(previous, current) {
  if (!previous || !current) return null;
  if (!isFiniteNumber(previous.brg) || !isFiniteNumber(current.brg)) return null;
  const speed = effectiveSpeed(current);
  if (speed === null) return null;
  const elapsedMs = current.t - previous.t;
  if (elapsedMs < MIN_STEP_MS || elapsedMs > MAX_GAP_MS) return null;
  if (speed / 3.6 < 0.5) return 0;
  const omega = (bearingDeltaDegrees(previous.brg, current.brg) / DEG_PER_RAD) / (elapsedMs / 1000);
  return clampG((speed / 3.6) * omega / STANDARD_GRAVITY);
}

/**
 * Longitudinal load from the speed difference between two fixes (`dv / dt`).
 * @returns {number|null} g, or null for the first sample / a gap longer than 3 s.
 */
export function longitudinalGFromSpeed(previous, current) {
  if (!previous || !current) return null;
  const previousSpeed = effectiveSpeed(previous);
  const speed = effectiveSpeed(current);
  if (previousSpeed === null || speed === null) return null;
  const elapsedMs = current.t - previous.t;
  if (elapsedMs < MIN_STEP_MS || elapsedMs > MAX_GAP_MS) return null;
  const acceleration = (speed - previousSpeed) / 3.6 / (elapsedMs / 1000);
  return clampG(acceleration / STANDARD_GRAVITY);
}

/**
 * Returns a copy of [samples] with `glat` / `glon` added where they are missing and can be derived;
 * an axis the log already records is kept as it is.
 *
 * The steering channel wins for the lateral term (that is what the app records and what
 * `GForceEstimator` uses); the bearing yaw rate is the fallback for older logs. Keys are omitted,
 * never written as null, so the codec's additive-schema rule holds and a log without the needed
 * channels stays byte-identical apart from key order.
 */
export function deriveLoadTransfer(samples) {
  return samples.map((sample, index) => {
    const previous = index > 0 ? samples[index - 1] : null;
    const lateral = isFiniteNumber(sample.str)
      ? lateralGFromSteering(effectiveSpeed(sample), sample.str)
      : lateralGFromBearing(previous, sample);
    const longitudinal = longitudinalGFromSpeed(previous, sample);

    const rounded = { ...sample };
    // Fill the missing keys only: `add-g-load` writes its result back over the recorder's log, and
    // a recorded axis (the app prefers GPS speed for the longitudinal term) must never be replaced
    // by this helper's coarser estimate.
    if (lateral !== null && !isFiniteNumber(sample.glat)) rounded.glat = Number(lateral.toFixed(3));
    if (longitudinal !== null && !isFiniteNumber(sample.glon)) {
      rounded.glon = Number(longitudinal.toFixed(3));
    }
    return rounded;
  });
}
