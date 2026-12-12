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

test('keeps folding a torn pair the recorded course supports', () => {
  // The wheel holds straight and the reading is a tier high: folding is the whole point, and the
  // course guard must not release it.
  const inputs = [
    { t: 0, kph: 79, str: 0.2, brg: 200 },
    { t: 1000, kph: 79, str: 25.8, brg: 200 },
    { t: 2000, kph: 79, str: 25.8, brg: 200.4 },
    { t: 3000, kph: 79, str: 0.4, brg: 200.6 },
  ];
  const { samples, folded, released } = deglitchSamples(inputs);
  assert.deepEqual(
    samples.map((sample) => sample.str),
    [0.2, 0.2, 0.2, 0.4],
  );
  assert.equal(folded, 2);
  assert.equal(released, 0);
});

test('releases a fold when the trusted angle is the stale one', () => {
  // 27° adopted while parking, then a straight 30 km/h stretch: the honest 1.6° readings are one
  // tier below the stale angle and would fold onto it for as long as the drive lasts. The reading
  // already folded before the course could outvote the angle is corrected with the rest.
  const straight = (angles) => angles.map((str, index) => ({ t: index * 1000, kph: 30, str, brg: 90 }));
  const withCourse = deglitchSamples(straight([27, 27, 1.6, 1.6, 1.6, 1.6]));
  assert.deepEqual(
    withCourse.samples.map((sample) => sample.str),
    [27, 27, 1.6, 1.6, 1.6, 1.6],
  );
  assert.equal(withCourse.released, 1);
  assert.equal(withCourse.folded, 0);
  assert.equal(withCourse.corrected, 1);

  // The same log without a course keeps the old rules, which cannot see the stale angle at all.
  const withoutCourse = deglitchSamples(straight([27, 27, 1.6, 1.6, 1.6, 1.6]).map(({ brg, ...rest }) => rest));
  assert.deepEqual(
    withoutCourse.samples.map((sample) => sample.str),
    [27, 27, 27.2, 27.2, 27.2, 27.2],
  );
  assert.equal(withoutCourse.released, 0);
  assert.equal(withoutCourse.corrected, 0);
});

test('corrects the folds a release proves wrong and leaves later readings alone', () => {
  // A stale 27° anchor holds a straight 24 km/h stretch (each honest reading folds onto it) until the
  // course releases it. Every folded reading is rewritten, and the glat derived from the wrong angle
  // is recomputed from the right one.
  const inputs = [
    { t: 0, kph: 20, str: 27, brg: 90, glat: 0.2 },
    { t: 1000, kph: 24, str: 1.6, brg: 90, glat: 0.19 },
    { t: 2000, kph: 24, str: 1.6, brg: 90, glat: 0.19 },
    { t: 3000, kph: 24, str: 1.6, brg: 90, glat: 0.19 },
  ];
  const { samples, corrected, released, gRecomputed } = deglitchSamples(inputs);
  assert.deepEqual(
    samples.map((sample) => sample.str),
    [27, 1.6, 1.6, 1.6],
  );
  assert.equal(released, 1);
  assert.equal(corrected, 2);
  assert.ok(gRecomputed >= corrected);
  // A corrected fold is the input sample again, glat included: the tool never invents a channel.
  assert.deepEqual(samples[1], inputs[1]);
});

test('follows a real tier-sized movement the recorded course confirms', () => {
  // 26° at 60 km/h turns the car about 10°/s, so the course backs the reading, not the fold.
  const inputs = [
    { t: 0, kph: 60, str: 0.2, brg: 90 },
    { t: 1000, kph: 60, str: 25.8, brg: 100.4 },
    { t: 2000, kph: 60, str: 25.8, brg: 110.8 },
    { t: 3000, kph: 60, str: 26.0, brg: 121 },
  ];
  const { samples, released } = deglitchSamples(inputs);
  assert.equal(samples.at(-1).str, 26);
  assert.equal(released, 1);
});

test('keeps folding a torn reading that arrives after the guard has warmed up', () => {
  // The first four fixes are a real tier-sized turn the course confirms, so the guard releases and its
  // window fills with honest 25.8° readings. The last reading flips two tiers the other way while the
  // car keeps turning right: the earlier readings fit the course, but the candidate itself does not.
  const inputs = [
    { t: 0, kph: 60, str: 0.2, brg: 90 },
    { t: 1000, kph: 60, str: 25.8, brg: 100.4 },
    { t: 2000, kph: 60, str: 25.8, brg: 110.8 },
    { t: 3000, kph: 60, str: 26.0, brg: 121 },
    { t: 4000, kph: 60, str: -25.4, brg: 131.2 },
  ];
  const { samples, folded, released, corrected } = deglitchSamples(inputs);
  assert.deepEqual(
    samples.map((sample) => sample.str),
    [0.2, 25.8, 25.8, 26, 25.8],
  );
  assert.equal(folded, 1);
  assert.equal(released, 1);
  assert.equal(corrected, 2);
});

test('reaches the course evidence span at the recorder half-second cadence', () => {
  // 500 ms fixes are what the recorder allows, and three of them span only 1500 ms: the history has to
  // be kept by coverage, or the guard abstains for the whole drive.
  const inputs = Array.from({ length: 8 }, (_, index) => ({ t: index * 500, kph: 30, str: 1.6, brg: 90 }));
  inputs[0] = { t: 0, kph: 30, str: 27, brg: 90 };
  const { samples, released, corrected } = deglitchSamples(inputs);
  assert.deepEqual(
    samples.map((sample) => sample.str),
    [27, 1.6, 1.6, 1.6, 1.6, 1.6, 1.6, 1.6],
  );
  assert.equal(released, 1);
  assert.equal(corrected, 3);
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
