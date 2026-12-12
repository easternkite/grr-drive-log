#!/usr/bin/env node
/**
 * Cleans the torn MDPS steering angle out of a drive log recorded before the recorder did it.
 *
 * `steering_range` faults — a `256`-count (`25.6°`) step when the two bytes of the `220101` answer
 * come from different CAN frames, and one-frame spikes to a physically impossible angle — make a
 * straight highway stretch read `+49.8°` and push the derived `glat` to `1.04 g`. The angle is in
 * real degrees, so the fix is to fold the byte step and hold through the spike (the rules of
 * `SteeringAngleFilter`), not to rescale the channel: dividing by ten would render a real ±490°
 * parking turn as ±49°. A log that carries the receiver's course also gets the filter's guard against
 * folding an honest reading onto a stale trusted angle, and the folds that guard overturns are
 * rewritten here (see `src/deglitch.js`).
 *
 *   node tools/deglitch-steering.mjs --in samples/drive.json [--out clean.json] [--no-g]
 *
 * Every other key and the sample order stay untouched, and the output keeps the input's formatting.
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { deglitchSamples } from '../src/deglitch.js';
import { validateDriveLog } from '../src/schema.js';

const args = process.argv.slice(2);

function readFlag(name) {
  const index = args.indexOf(name);
  return index >= 0 ? args[index + 1] ?? null : null;
}

const input = readFlag('--in');
if (!input) {
  console.error('usage: node tools/deglitch-steering.mjs --in <log.json> [--out <log.json>] [--no-g]');
  process.exit(2);
}
const target = readFlag('--out') ?? input;
const recomputeG = !args.includes('--no-g');
const raw = readFileSync(input, 'utf8');
const log = validateDriveLog(JSON.parse(raw));

const before = log.samples.filter((sample) => typeof sample.str === 'number');
const maxAbsBefore = before.reduce((max, sample) => Math.max(max, Math.abs(sample.str)), 0);
const { samples, folded, held, released, corrected, gRecomputed } = deglitchSamples(log.samples, { recomputeG });
log.samples = samples;
validateDriveLog(log);

const maxAbsAfter = log.samples
  .filter((sample) => typeof sample.str === 'number')
  .reduce((max, sample) => Math.max(max, Math.abs(sample.str)), 0);

const pretty = raw.includes('\n  ');
writeFileSync(target, pretty ? `${JSON.stringify(log, null, 2)}\n` : JSON.stringify(log));

console.log(
  `wrote ${target}: ${log.samples.length} samples, ${before.length} with str, ` +
    `${folded} tier step(s) folded, ${held} spike(s) held, ${released} fold(s) released by the course, ` +
    `${corrected} corrected, ${gRecomputed} glat recomputed`,
);
console.log(`max |str| ${maxAbsBefore.toFixed(1)}° -> ${maxAbsAfter.toFixed(1)}°`);
