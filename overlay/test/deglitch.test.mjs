import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';
import {
  ACCEPTED,
  FOLDED,
  HELD,
  SteeringDeglitcher,
  TIER_STEP_DEG,
  deglitchSamples,
} from '../src/deglitch.js';

const close = (actual, expected, tolerance = 0.05) => {
  assert.ok(
    Math.abs(actual - expected) <= tolerance,
    `expected ${actual} to be within ${tolerance} of ${expected}`,
  );
};

/** Samples 1 s apart at [speedKph] so the filter sees the same cadence a real log has. */
const samplesAt = (speedKph, angles) =>
  angles.map((str, index) => ({ t: index * 1000, kph: speedKph, str }));

test('folds a torn byte pair back onto the straight-ahead angle', () => {
  const inputs = samplesAt(79, [0.2, 25.8, 51.4, 25.8, 0.4]);
  const { samples, folded } = deglitchSamples(inputs);
  assert.deepEqual(
    samples.map((sample) => sample.str),
    [0.2, 0.2, 0.2, 0.2, 0.4],
  );
  assert.equal(folded, 3);
});

test('folds two tiers at highway speed but only one between 20 and 40 km/h', () => {
  const fast = deglitchSamples(samplesAt(79, [0.2, 51.4])).samples.map((s) => s.str);
  assert.deepEqual(fast, [0.2, 0.2]);

  // At city speed a genuine sharp turn can move the wheel that far in a second, so two tiers are
  // left alone and the rate limit accepts the jump.
  const slow = deglitchSamples(samplesAt(30, [0.2, 51.4])).samples.map((s) => s.str);
  assert.deepEqual(slow, [0.2, 51.4]);
});

test('below 20 km/h a 25.6 degree step is a real parking turn', () => {
  const inputs = samplesAt(6, [0, 25.6, 51.2, 486.4]);
  const { samples } = deglitchSamples(inputs);
  assert.deepEqual(
    samples.map((sample) => sample.str),
    [0, 25.6, 51.2, 486.4],
  );
});

test('holds through a one-frame spike and follows the next honest reading', () => {
  const inputs = samplesAt(78.6, [0.3, -487.4, -1.4]);
  const filter = new SteeringDeglitcher();
  const kept = inputs.map((sample) => filter.accept(sample.str, sample.kph, sample.t));
  assert.deepEqual(kept, [0.3, 0.3, -1.4]);
  assert.equal(filter.lastDecision, ACCEPTED);
});

test('re-anchors after three rejected jumps in a row', () => {
  const filter = new SteeringDeglitcher();
  const kept = [0, 100, 100, 100, 100].map((angle, index) =>
    filter.accept(angle, 78.6, index * 1000),
  );
  assert.deepEqual(kept, [0, 0, 0, 0, 100]);
});

test('a gap longer than five seconds is not compared', () => {
  const filter = new SteeringDeglitcher();
  assert.equal(filter.accept(0, 78.6, 0), 0);
  assert.equal(filter.accept(400, 78.6, 6000), 400);
});

test('reports how each reading was decided', () => {
  const filter = new SteeringDeglitcher();
  filter.accept(0.2, 79, 0);
  assert.equal(filter.lastDecision, ACCEPTED);
  filter.accept(25.8, 79, 1000);
  assert.equal(filter.lastDecision, FOLDED);
  filter.accept(-487.4, 79, 2000);
  assert.equal(filter.lastDecision, HELD);
});

test('recomputes glat from the cleaned angle so the pair stays consistent', () => {
  const inputs = [
    { t: 0, kph: 79, str: 0, glat: 0 },
    { t: 1000, kph: 79, str: 25.4, glat: 1.042 },
  ];
  const { samples, gRecomputed } = deglitchSamples(inputs);
  assert.equal(samples[1].str, -0.2);
  assert.equal(gRecomputed, 1);
  close(samples[1].glat, 0.0, 0.01);
});

test('keeps a genuine corner and its glat untouched', () => {
  const inputs = [{ t: 0, kph: 28, str: 54, glat: 0.143 }];
  const { samples, folded, held, gRecomputed } = deglitchSamples(inputs);
  assert.equal(folded, 0);
  assert.equal(held, 0);
  assert.equal(gRecomputed, 0);
  assert.deepEqual(samples[0], inputs[0]);
});

test('leaves samples without a steering channel alone', () => {
  const inputs = [{ t: 0, kph: 40 }, { t: 1000, kph: 41, glat: 0.1 }];
  const { samples } = deglitchSamples(inputs);
  assert.deepEqual(samples, inputs);
});

test('the tier step is the 256 count byte of the 0.1 degree answer', () => {
  assert.equal(TIER_STEP_DEG, 25.6);
});

test('the CLI rewrites a log and leaves its other keys and formatting alone', () => {
  const directory = mkdtempSync(join(tmpdir(), 'grr-deglitch-'));
  const input = join(directory, 'log.json');
  const output = join(directory, 'clean.json');
  const log = {
    schemaVersion: 1,
    session: { id: 'test-session', startedAtMillis: 0, endedAtMillis: 3000 },
    samples: [
      { t: 0, lat: 37.5, lon: 127.0, kph: 79, str: 0.2, glat: 0 },
      { t: 1000, lat: 37.5001, lon: 127.0, kph: 79, str: 25.8, glat: 1.042 },
      { t: 2000, lat: 37.5002, lon: 127.0, kph: 79, str: 0.4 },
    ],
  };
  writeFileSync(input, `${JSON.stringify(log, null, 2)}\n`);

  const run = spawnSync(
    process.execPath,
    [join(import.meta.dirname, '..', 'tools', 'deglitch-steering.mjs'), '--in', input, '--out', output],
    { encoding: 'utf8' },
  );
  assert.equal(run.status, 0, run.stderr);

  const cleaned = JSON.parse(readFileSync(output, 'utf8'));
  assert.deepEqual(
    cleaned.samples.map((sample) => sample.str),
    [0.2, 0.2, 0.4],
  );
  assert.deepEqual(
    cleaned.samples.map((sample) => [sample.t, sample.lat, sample.lon, sample.kph]),
    log.samples.map((sample) => [sample.t, sample.lat, sample.lon, sample.kph]),
  );
  assert.match(run.stdout, /1 tier step\(s\) folded/);
  assert.match(run.stdout, /max \|str\| 25\.8° -> 0\.4°/);
});
