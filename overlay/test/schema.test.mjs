import assert from 'node:assert/strict';
import { test } from 'node:test';
import { readFileSync } from 'node:fs';
import { DriveLogError, parseDriveLog, sessionDurationMs, validateDriveLog } from '../src/schema.js';

function log(overrides = {}) {
  return {
    schemaVersion: 1,
    session: {
      id: '20261202T053000-7c1a',
      startedAtMillis: 1796193000000,
      endedAtMillis: 1796193002000,
      vehicle: { name: 'Grandeur IG', markerAsset: 'grandeur-ig-marker-black-v2.png' },
      trigger: { kind: 'car_bluetooth' },
    },
    samples: [
      { t: 0, lat: 37.5, lon: 127.0, kph: 0 },
      { t: 1000, lat: 37.501, lon: 127.0, kph: 40 },
      { t: 2000, lat: 37.502, lon: 127.0, kph: 45 },
    ],
    ...overrides,
  };
}

test('accepts a valid v1 log', () => {
  const parsed = parseDriveLog(JSON.stringify(log()));
  assert.equal(parsed.samples.length, 3);
  assert.equal(sessionDurationMs(parsed), 2000);
});

test('rejects an unknown schema version', () => {
  assert.throws(
    () => validateDriveLog(log({ schemaVersion: 2 })),
    (error) => error instanceof DriveLogError && error.reason === 'UNSUPPORTED_SCHEMA',
  );
});

test('rejects out-of-order samples', () => {
  const broken = log();
  broken.samples = [broken.samples[1], broken.samples[0]];
  assert.throws(
    () => validateDriveLog(broken),
    (error) => error.reason === 'INVALID_SAMPLE_ORDER',
  );
});

test('rejects impossible coordinates, speed and bearing', () => {
  const badLat = log();
  badLat.samples[0].lat = 91;
  assert.throws(() => validateDriveLog(badLat), (error) => error.reason === 'INVALID_COORDINATE');

  const badSpeed = log();
  badSpeed.samples[0].kph = -1;
  assert.throws(() => validateDriveLog(badSpeed), (error) => error.reason === 'INVALID_SPEED');

  const badBearing = log();
  badBearing.samples[0].brg = 360;
  assert.throws(() => validateDriveLog(badBearing), (error) => error.reason === 'INVALID_BEARING');
});

test('rejects broken JSON and an empty session id', () => {
  assert.throws(() => parseDriveLog('{nope'), (error) => error.reason === 'INVALID_JSON');
  const noId = log();
  noId.session.id = ' ';
  assert.throws(() => validateDriveLog(noId), (error) => error.reason === 'EMPTY_SESSION_ID');
});

test('rejects a session that ends before it starts', () => {
  const inverted = log();
  inverted.session.endedAtMillis = 1;
  assert.throws(() => validateDriveLog(inverted), (error) => error.reason === 'INVALID_TIME_RANGE');
});

test('rejects out-of-range UDS telemetry fields', () => {
  const badBrake = log();
  badBrake.samples[0].brk = 120;
  assert.throws(
    () => validateDriveLog(badBrake),
    (error) => error instanceof DriveLogError && error.reason === 'INVALID_TELEMETRY',
  );

  const badAccel = log();
  badAccel.samples[0].apd = -1;
  assert.throws(
    () => validateDriveLog(badAccel),
    (error) => error instanceof DriveLogError && error.reason === 'INVALID_TELEMETRY',
  );

  const badSteering = log();
  badSteering.samples[0].str = 721;
  assert.throws(
    () => validateDriveLog(badSteering),
    (error) => error instanceof DriveLogError && error.reason === 'INVALID_TELEMETRY',
  );
});

test('the committed sample log validates against the current schema', () => {
  const sample = parseDriveLog(readFileSync('samples/sample-drive.json', 'utf8'));
  assert.equal(sample.samples.length, 640);
  assert.equal(sessionDurationMs(sample), 640_000);
  assert.equal(sample.session.trigger.kind, 'car_bluetooth');
  assert.ok(sample.samples.every((point) => point.lat > 37 && point.lat < 38));
});
