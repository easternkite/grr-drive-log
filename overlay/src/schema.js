/**
 * Drive-log schema v1: parsing and validation shared by the preview and the CLI renderer.
 *
 * The Kotlin recorder writes this format; the renderer must reject anything it cannot trust rather
 * than drawing a broken HUD. Invariants mirror `DriveLogCodec.validate` in `core/driveloop`.
 */

import { normalizeGearSelector } from './format.js';

export const SCHEMA_VERSION = 1;

export class DriveLogError extends Error {
  constructor(reason, message) {
    super(message);
    this.name = 'DriveLogError';
    this.reason = reason;
  }
}

const isFiniteNumber = (value) => typeof value === 'number' && Number.isFinite(value);

const MIN_STEERING_DEG = -720;
const MAX_STEERING_DEG = 720;
const MAX_PERCENT = 100;
const MAX_GEAR = 10;
const MAX_SELECTOR_GEAR = 8;
const MAX_RPM = 20000;
const MAX_OBD_SPEED_KPH = 500;
const MAX_G = 2;

function requireTelemetry(index, name, value, minimum, maximum) {
  if (!isFiniteNumber(value) || value < minimum || value > maximum) {
    throw new DriveLogError(
      'INVALID_TELEMETRY',
      `sample ${index} has ${name} ${value} outside ${minimum}..${maximum}`,
    );
  }
}

/**
 * Validates a decoded log and returns it unchanged.
 * @param {unknown} data
 * @returns {{schemaVersion:number, session:object, samples:Array<object>}}
 */
export function validateDriveLog(data) {
  if (data === null || typeof data !== 'object' || Array.isArray(data)) {
    throw new DriveLogError('INVALID_JSON', 'drive log must be a JSON object');
  }
  const schemaVersion = data.schemaVersion ?? SCHEMA_VERSION;
  if (schemaVersion !== SCHEMA_VERSION) {
    throw new DriveLogError(
      'UNSUPPORTED_SCHEMA',
      `unsupported drive log schema ${schemaVersion}; expected ${SCHEMA_VERSION}`,
    );
  }
  const session = data.session;
  if (!session || typeof session.id !== 'string' || session.id.trim() === '') {
    throw new DriveLogError('EMPTY_SESSION_ID', 'session.id must be a non-empty string');
  }
  if (!isFiniteNumber(session.startedAtMillis) || session.startedAtMillis < 0) {
    throw new DriveLogError('INVALID_TIME_RANGE', 'session.startedAtMillis must be a millisecond stamp');
  }
  if (session.endedAtMillis != null) {
    if (!isFiniteNumber(session.endedAtMillis) || session.endedAtMillis < session.startedAtMillis) {
      throw new DriveLogError('INVALID_TIME_RANGE', 'session.endedAtMillis must not precede the start');
    }
  }
  // A start-slate stamp outside the session window would flip the sign of the video offset without
  // any later step noticing, so both bounds are checked here as well as in `DriveLogCodec.validate`.
  if (session.syncBeepAtMillis != null) {
    if (
      !isFiniteNumber(session.syncBeepAtMillis) ||
      session.syncBeepAtMillis < session.startedAtMillis ||
      (session.endedAtMillis != null && session.syncBeepAtMillis > session.endedAtMillis)
    ) {
      throw new DriveLogError(
        'INVALID_TIME_RANGE',
        `session.syncBeepAtMillis ${session.syncBeepAtMillis} is outside ${session.startedAtMillis}..${session.endedAtMillis}`,
      );
    }
  }
  // The visual pre-drive mark carries the same risk as the beep and gets the same window.
  const anchor = session.syncAnchor;
  if (anchor != null) {
    if (
      typeof anchor !== 'object' ||
      typeof anchor.kind !== 'string' ||
      anchor.kind.trim() === '' ||
      !isFiniteNumber(anchor.atMillis) ||
      anchor.atMillis < session.startedAtMillis ||
      (session.endedAtMillis != null && anchor.atMillis > session.endedAtMillis)
    ) {
      throw new DriveLogError(
        'INVALID_TIME_RANGE',
        `session.syncAnchor is outside ${session.startedAtMillis}..${session.endedAtMillis}`,
      );
    }
  }
  if (!Array.isArray(data.samples)) {
    throw new DriveLogError('INVALID_JSON', 'samples must be an array');
  }

  let previousOffset = -Infinity;
  data.samples.forEach((sample, index) => {
    if (!sample || typeof sample !== 'object') {
      throw new DriveLogError('INVALID_JSON', `sample ${index} is not an object`);
    }
    const offset = sample.t;
    if (!isFiniteNumber(offset) || offset < 0 || offset < previousOffset) {
      throw new DriveLogError(
        'INVALID_SAMPLE_ORDER',
        `sample ${index} has offset ${offset} after ${previousOffset}`,
      );
    }
    previousOffset = offset;
    if (!isFiniteNumber(sample.lat) || sample.lat < -90 || sample.lat > 90) {
      throw new DriveLogError('INVALID_COORDINATE', `sample ${index} has latitude ${sample.lat}`);
    }
    if (!isFiniteNumber(sample.lon) || sample.lon < -180 || sample.lon > 180) {
      throw new DriveLogError('INVALID_COORDINATE', `sample ${index} has longitude ${sample.lon}`);
    }
    if (sample.kph != null && (!isFiniteNumber(sample.kph) || sample.kph < 0)) {
      throw new DriveLogError('INVALID_SPEED', `sample ${index} has speed ${sample.kph}`);
    }
    if (sample.brg != null && (!isFiniteNumber(sample.brg) || sample.brg < 0 || sample.brg >= 360)) {
      throw new DriveLogError('INVALID_BEARING', `sample ${index} has bearing ${sample.brg}`);
    }
    if (sample.str != null) {
      requireTelemetry(index, 'steering', sample.str, MIN_STEERING_DEG, MAX_STEERING_DEG);
    }
    if (sample.brk != null) {
      requireTelemetry(index, 'brake', sample.brk, 0, MAX_PERCENT);
    }
    if (sample.apd != null) {
      requireTelemetry(index, 'accel pedal', sample.apd, 0, MAX_PERCENT);
    }
    if (sample.gear != null) {
      if (!Number.isInteger(sample.gear) || sample.gear < 0 || sample.gear > MAX_GEAR) {
        throw new DriveLogError(
          'INVALID_TELEMETRY',
          `sample ${index} has gear ${sample.gear} outside 0..${MAX_GEAR}`,
        );
      }
    }
    if (sample.gsel != null) {
      const selector = normalizeGearSelector(sample.gsel);
      if (selector === null) {
        throw new DriveLogError(
          'INVALID_TELEMETRY',
          `sample ${index} has selector ${sample.gsel}, which is not P, R, N, D1..D${MAX_SELECTOR_GEAR} or M1..M${MAX_SELECTOR_GEAR}`,
        );
      }
      if (sample.gman != null && typeof sample.gman !== 'boolean') {
        throw new DriveLogError('INVALID_TELEMETRY', `sample ${index} has a non-boolean gman`);
      }
      if (sample.gman != null && sample.gman !== selector.startsWith('M')) {
        throw new DriveLogError(
          'INVALID_TELEMETRY',
          `sample ${index} has selector ${sample.gsel} with manual=${sample.gman}`,
        );
      }
    } else if (sample.gman != null) {
      throw new DriveLogError('INVALID_TELEMETRY', `sample ${index} carries gman without gsel`);
    }
    if (sample.ohd != null && typeof sample.ohd !== 'boolean') {
      throw new DriveLogError('INVALID_TELEMETRY', `sample ${index} has a non-boolean ohd`);
    }
    // A coarse fix is kept so the route does not tear; a reader has to see which points it may trust.
    if (sample.apx != null && typeof sample.apx !== 'boolean') {
      throw new DriveLogError('INVALID_TELEMETRY', `sample ${index} has a non-boolean apx`);
    }
  });

  // The high-rate timeline is additive: a log without it (no adapter, or an older recording) is valid.
  // When it is present the same windows apply as on a sample, because the values come from the same bus.
  if (data.motion != null) {
    if (!Array.isArray(data.motion)) {
      throw new DriveLogError('INVALID_JSON', 'motion must be an array');
    }
    let previousMotionOffset = -Infinity;
    data.motion.forEach((entry, index) => {
      if (!entry || typeof entry !== 'object') {
        throw new DriveLogError('INVALID_JSON', `motion ${index} is not an object`);
      }
      const offset = entry.t;
      if (!isFiniteNumber(offset) || offset < 0 || offset < previousMotionOffset) {
        throw new DriveLogError(
          'INVALID_SAMPLE_ORDER',
          `motion ${index} has offset ${offset} after ${previousMotionOffset}`,
        );
      }
      previousMotionOffset = offset;
      if (entry.rpm != null) requireTelemetry(index, 'motion rpm', entry.rpm, 0, MAX_RPM);
      if (entry.okph != null) requireTelemetry(index, 'motion obd speed', entry.okph, 0, MAX_OBD_SPEED_KPH);
      if (entry.str != null) requireTelemetry(index, 'motion steering', entry.str, MIN_STEERING_DEG, MAX_STEERING_DEG);
      if (entry.brk != null) requireTelemetry(index, 'motion brake', entry.brk, 0, MAX_PERCENT);
      if (entry.apd != null) requireTelemetry(index, 'motion accel pedal', entry.apd, 0, MAX_PERCENT);
      if (entry.glat != null) requireTelemetry(index, 'motion lateral g', entry.glat, -MAX_G, MAX_G);
      if (entry.glon != null) requireTelemetry(index, 'motion longitudinal g', entry.glon, -MAX_G, MAX_G);
      if (entry.ohd != null && typeof entry.ohd !== 'boolean') {
        throw new DriveLogError('INVALID_TELEMETRY', `motion ${index} has a non-boolean ohd`);
      }
    });
  }

  return data;
}

/** Parses JSON text and validates it. */
export function parseDriveLog(text) {
  let data;
  try {
    data = JSON.parse(text);
  } catch (error) {
    throw new DriveLogError('INVALID_JSON', `drive log is not valid JSON: ${error.message}`);
  }
  return validateDriveLog(data);
}

/** Session duration in milliseconds: the recorded window, or the last sample. */
export function sessionDurationMs(log) {
  const { session, samples } = log;
  if (session.endedAtMillis != null) return session.endedAtMillis - session.startedAtMillis;
  return samples.length > 0 ? samples[samples.length - 1].t : 0;
}
