import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createTrack, indexAt, sampleAt } from '../src/interpolate.js';

function makeLog(samples, endedAtMillis) {
  return {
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
}

const straight = [
  { t: 0, lat: 37.5, lon: 127.0, kph: 0, brg: 0 },
  { t: 1000, lat: 37.501, lon: 127.0, kph: 40, brg: 0 },
  { t: 2000, lat: 37.502, lon: 127.0, kph: 40, brg: 0 },
];

test('interpolates position and speed between fixes', () => {
  const track = createTrack(makeLog(straight));
  const middle = sampleAt(track, 500);
  assert.ok(Math.abs(middle.lat - 37.5005) < 1e-9, `lat ${middle.lat}`);
  assert.ok(Math.abs(middle.speedKph - 20) < 1e-6, `speed ${middle.speedKph}`);
  assert.equal(middle.index, 0);
  assert.equal(middle.held, false);
});

test('clamps time outside the session', () => {
  const track = createTrack(makeLog(straight));
  assert.equal(sampleAt(track, -500).elapsedMs, 0);
  const end = sampleAt(track, 99_000);
  assert.equal(end.elapsedMs, track.durationMs);
  assert.equal(end.lat, 37.502);
});

test('interpolates heading the short way around the compass', () => {
  const turning = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 30, brg: 350 },
    { t: 1000, lat: 37.501, lon: 127.0002, kph: 30, brg: 10 },
  ];
  const track = createTrack(makeLog(turning));
  const middle = sampleAt(track, 500);
  const distanceFromNorth = Math.min(middle.headingDeg, 360 - middle.headingDeg);
  assert.ok(distanceFromNorth < 1e-6, `heading ${middle.headingDeg} should be north`);
});

test('holds position through a long gap instead of sliding across the map', () => {
  const gappy = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 50, brg: 0 },
    { t: 30_000, lat: 37.52, lon: 127.0, kph: 50, brg: 0 },
  ];
  const track = createTrack(makeLog(gappy), { holdGapMillis: 5000 });
  const inside = sampleAt(track, 20_000);
  assert.equal(inside.held, true);
  assert.equal(inside.lat, 37.5);
  assert.equal(inside.speedKph, 0);
  const later = sampleAt(track, 29_999);
  assert.equal(later.held, true);
  const arrived = sampleAt(track, 30_000);
  assert.equal(arrived.held, false);
  assert.equal(arrived.lat, 37.52);
});

test('interpolates longitude across the antimeridian', () => {
  const crossing = [
    { t: 0, lat: 0, lon: 179.999, kph: 10, brg: 90 },
    { t: 1000, lat: 0, lon: -179.999, kph: 10, brg: 90 },
  ];
  const track = createTrack(makeLog(crossing));
  const middle = sampleAt(track, 500);
  assert.ok(Math.abs(Math.abs(middle.lon) - 180) < 0.01, `lon ${middle.lon} should stay at the seam`);
});

test('derives a heading from the track when the device omits bearings', () => {
  const noBearing = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 20 },
    { t: 1000, lat: 37.501, lon: 127.0, kph: 20 },
    { t: 2000, lat: 37.502, lon: 127.0, kph: 20 },
  ];
  const track = createTrack(makeLog(noBearing));
  assert.ok(Math.abs(track.bearings[1]) < 0.5, `bearing ${track.bearings[1]}`);
});

test('keeps the previous heading while stationary without a GPS bearing', () => {
  const stopped = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 40, brg: 90 },
    { t: 1000, lat: 37.5001, lon: 127.001, kph: 30, brg: 90 },
    { t: 2000, lat: 37.5001, lon: 127.001, kph: 0 },
    { t: 3000, lat: 37.5001, lon: 127.001, kph: 0 },
  ];
  const track = createTrack(makeLog(stopped));
  assert.ok(Math.abs(track.bearings[3] - 90) < 1e-6, `bearing ${track.bearings[3]}`);
});

test('cumulative distance and total are consistent', () => {
  const track = createTrack(makeLog(straight));
  assert.equal(track.cumulative.length, 3);
  assert.ok(track.totalMeters > 220 && track.totalMeters < 225, `total ${track.totalMeters}`);
  assert.equal(track.cumulative[2], track.totalMeters);
});

test('binary search finds the sample at or before a time', () => {
  const track = createTrack(makeLog(straight));
  assert.equal(indexAt(track, 0), 0);
  assert.equal(indexAt(track, 999), 0);
  assert.equal(indexAt(track, 1000), 1);
  assert.equal(indexAt(track, 5000), 2);
});

test('holds the gear across a span and leaves it absent without a reading', () => {
  const geared = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 40, brg: 0, gear: 3 },
    { t: 1000, lat: 37.501, lon: 127.0, kph: 50, brg: 0, gear: 4 },
    { t: 2000, lat: 37.502, lon: 127.0, kph: 60, brg: 0 },
  ];
  const track = createTrack(makeLog(geared));
  assert.equal(sampleAt(track, 0).gear, 3);
  // The held sample's gear wins over the next one, so the chip does not flip early.
  assert.equal(sampleAt(track, 999).gear, 3);
  assert.equal(sampleAt(track, 1500).gear, 4);
  // A sample without a gear borrows the next one; the final sample has none.
  assert.equal(sampleAt(track, 2500).gear, null);

  const plain = createTrack(makeLog(straight));
  assert.equal(sampleAt(plain, 500).gear, null);
});

test('holds the selector label across a span and borrows the next one', () => {
  const geared = [
    { t: 0, lat: 37.5, lon: 127.0, kph: 40, brg: 0, gsel: 'D3' },
    { t: 1000, lat: 37.501, lon: 127.0, kph: 50, brg: 0, gsel: 'M2', gman: true },
    { t: 2000, lat: 37.502, lon: 127.0, kph: 60, brg: 0 },
  ];
  const track = createTrack(makeLog(geared));
  assert.equal(sampleAt(track, 0).gearSelector, 'D3');
  assert.equal(sampleAt(track, 999).gearSelector, 'D3');
  assert.equal(sampleAt(track, 1500).gearSelector, 'M2');
  assert.equal(sampleAt(track, 2500).gearSelector, null);

  const plain = createTrack(makeLog(straight));
  assert.equal(sampleAt(plain, 500).gearSelector, null);
});
