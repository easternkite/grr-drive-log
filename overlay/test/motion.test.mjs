import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createTrack, motionAt, sampleAt, withMotion } from '../src/interpolate.js';

function makeLog(samples, motion, endedAtMillis) {
  const log = {
    schemaVersion: 1,
    session: {
      id: 'test-session',
      startedAtMillis: 1796193000000,
      endedAtMillis: endedAtMillis ?? 1796193000000 + samples[samples.length - 1].t,
      vehicle: { name: 'Grandeur IG' },
      trigger: { kind: 'manual' },
    },
    samples,
  };
  if (motion) log.motion = motion;
  return log;
}

test('reads the newest timeline entry at or before the frame time', () => {
  const motion = [{ t: 0 }, { t: 100 }, { t: 240 }];

  assert.equal(motionAt(motion, -1), null);
  assert.equal(motionAt(motion, 0).t, 0);
  assert.equal(motionAt(motion, 99).t, 0);
  assert.equal(motionAt(motion, 1_000).t, 240);
  assert.equal(motionAt([], 10), null);
  assert.equal(motionAt(undefined, 10), null);
});

test('the high-rate timeline steps the HUD channels instead of the fix-to-fix ramp', () => {
  const samples = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 60, brg: 0, rpm: 2000 },
    { t: 1000, lat: 37.5001, lon: 127.0, kph: 0, brg: 0, rpm: 700 },
  ];
  const motion = [
    { t: 0, okph: 60, rpm: 2000 },
    { t: 200, okph: 20, rpm: 1200, glon: -0.9 },
    { t: 300, okph: 0, rpm: 700, glon: -0.6 },
    { t: 500, okph: 0, rpm: 680 },
  ];
  const track = createTrack(makeLog(samples, motion));

  const early = sampleAt(track, 250);
  // Interpolated between the fixes this frame would read 45 km/h.
  assert.equal(early.speedKph, 20);
  assert.equal(early.rpm, 1200);
  assert.equal(early.longitudinalG, -0.9);

  const stopped = sampleAt(track, 700);
  assert.equal(stopped.speedKph, 0);
  assert.equal(stopped.rpm, 680);
});

test('a channel the timeline does not carry keeps the interpolated value', () => {
  const samples = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 24, brg: 0, str: -10 },
    { t: 1000, lat: 37.501, lon: 127.0, kph: 36, brg: 0, str: 10 },
  ];
  const motion = [{ t: 0, okph: 25 }, { t: 500, okph: 31 }];
  const track = createTrack(makeLog(samples, motion));

  const frame = sampleAt(track, 500);

  assert.equal(frame.speedKph, 31);
  assert.equal(frame.steeringDeg, 0);
});

test('a stationary hold entry freezes the frame instead of ramping back to life', () => {
  const samples = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 30, brg: 0, apd: 40, rpm: 2200 },
    { t: 2000, lat: 37.5008, lon: 127.0, kph: 30, brg: 0, apd: 40, rpm: 2200 },
  ];
  const motion = [
    { t: 0, okph: 0, rpm: 640, apd: 0, glat: 0, glon: 0, ohd: true },
    { t: 1000, okph: 0, rpm: 640, apd: 0, glat: 0, glon: 0, ohd: true },
  ];
  const track = createTrack(makeLog(samples, motion));

  const frame = sampleAt(track, 1500);

  assert.equal(frame.speedKph, 0);
  assert.equal(frame.rpm, 640);
  assert.equal(frame.accelPedalPercent, 0);
  assert.equal(frame.obdHold, true);
});

test('a hold flag on the samples alone blocks the ramp into it', () => {
  const samples = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 20, brg: 0, apd: 30 },
    { t: 2000, lat: 37.5002, lon: 127.0, kph: 0, brg: 0, apd: 0, ohd: true },
    { t: 4000, lat: 37.501, lon: 127.0, kph: 30, brg: 0, apd: 40 },
  ];
  const track = createTrack(makeLog(samples));

  const before = sampleAt(track, 1000);
  assert.equal(before.speedKph, 20);
  assert.equal(before.accelPedalPercent, 30);

  const atHold = sampleAt(track, 2500);
  assert.equal(atHold.speedKph, 0);
  assert.equal(atHold.accelPedalPercent, 0);
});

test('a log without a timeline interpolates exactly as before', () => {
  const samples = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 40, brg: 0, rpm: 1500 },
    { t: 1000, lat: 37.501, lon: 127.0, kph: 60, brg: 0, rpm: 2500 },
  ];
  const track = createTrack(makeLog(samples));

  const frame = sampleAt(track, 500);

  assert.equal(frame.speedKph, 50);
  assert.equal(frame.rpm, 2000);
  assert.equal(frame.obdHold, false);
});

test('withMotion leaves a frame alone when the timeline starts later', () => {
  const track = createTrack(makeLog([{ t: 0, lat: 37.5, lon: 127.0, kph: 10 }], [{ t: 500, okph: 55 }]));
  const frame = sampleAt(track, 100);
  const unchanged = withMotion(track, frame, 100);

  assert.equal(unchanged.speedKph, frame.speedKph);
});
