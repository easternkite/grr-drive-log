import test from 'node:test';
import assert from 'node:assert/strict';
import {
  MAX_G,
  deriveLoadTransfer,
  lateralGFromBearing,
  lateralGFromSteering,
  longitudinalGFromSpeed,
} from '../src/gforce.js';

const close = (actual, expected, tolerance = 0.01) => {
  assert.ok(
    Math.abs(actual - expected) <= tolerance,
    `expected ${actual} to be within ${tolerance} of ${expected}`,
  );
};

test('steering lateral g reads positive to the right and clamps at 1.5 g', () => {
  close(lateralGFromSteering(50, 20), 0.166, 0.01);
  close(lateralGFromSteering(50, -20), -0.166, 0.01);
  assert.equal(lateralGFromSteering(50, 600), MAX_G);
  assert.equal(lateralGFromSteering(50, -600), -MAX_G);
  assert.equal(lateralGFromSteering(0, 90), 0);
  assert.equal(lateralGFromSteering(null, 20), null);
});

test('a right-hand course change gives positive lateral g', () => {
  const previous = { t: 0, kph: 50, brg: 0 };
  const current = { t: 1000, kph: 50, brg: 10 };
  close(lateralGFromBearing(previous, current), 0.247, 0.01);

  const leftTurn = { t: 1000, kph: 50, brg: 350 };
  close(lateralGFromBearing(previous, leftTurn), -0.247, 0.01);

  assert.equal(lateralGFromBearing(null, current), null);
  assert.equal(lateralGFromBearing(previous, { t: 4000, kph: 50, brg: 10 }), null);
});

test('longitudinal g follows acceleration and braking', () => {
  close(longitudinalGFromSpeed({ t: 0, kph: 40 }, { t: 1000, kph: 50 }), 0.283, 0.01);
  close(longitudinalGFromSpeed({ t: 0, kph: 50 }, { t: 1000, kph: 40 }), -0.283, 0.01);
  assert.equal(longitudinalGFromSpeed(null, { t: 1000, kph: 50 }), null);
  assert.equal(longitudinalGFromSpeed({ t: 0, kph: 50 }, { t: 100, kph: 50 }), null);
});

test('deriveLoadTransfer adds keys only where they can be derived', () => {
  const samples = [
    { t: 0, kph: 30, brg: 0 },
    { t: 1000, kph: 40, brg: 5 },
    { t: 2000, kph: 45, brg: 10 },
  ];
  const derived = deriveLoadTransfer(samples);

  assert.equal(derived[0].glat, undefined);
  assert.equal(derived[0].glon, undefined);
  assert.ok(derived[1].glat > 0);
  assert.ok(derived[1].glon > 0);
  assert.ok(derived[2].glat > 0);
  // The input objects are not mutated.
  assert.equal(samples[1].glat, undefined);
});

test('deriveLoadTransfer keeps the G values a log already recorded', () => {
  // The recorder prefers GPS speed over `okph`, so its own axes can differ from this helper's.
  // `add-g-load` writes the result back over the log, so a present axis must stay untouched.
  const samples = [
    { t: 0, kph: 50, okph: 40, str: 20, brg: 0, glat: 0.111, glon: -0.004 },
    { t: 1000, kph: 50, okph: 40, str: 20, brg: 0, glat: 0.111 },
    { t: 2000, kph: 50, okph: 40, str: 20, brg: 0, glon: 0.004 },
  ];
  const derived = deriveLoadTransfer(samples);

  assert.equal(derived[0].glat, 0.111);
  assert.equal(derived[0].glon, -0.004);
  // The missing axis is still derived while the present one is kept.
  assert.equal(derived[1].glat, 0.111);
  assert.equal(derived[1].glon, 0);
  assert.equal(derived[2].glat, Number(lateralGFromSteering(40, 20).toFixed(3)));
  assert.equal(derived[2].glon, 0.004);
  // The inputs are not mutated.
  assert.equal(samples[1].glon, undefined);
});

test('the steering channel wins over the course when both exist', () => {
  const samples = [
    { t: 0, kph: 50, brg: 0, str: 0 },
    { t: 1000, kph: 50, brg: 90, str: 20 },
  ];
  const derived = deriveLoadTransfer(samples);
  close(derived[1].glat, 0.166, 0.01);
});
