#!/usr/bin/env node
/**
 * Adds the derived `glat` / `glon` load-transfer keys to an existing drive log in place.
 *
 * The HUD's G widget draws an en dash whenever a sample has no G values, so logs recorded before the
 * estimator existed — and hand-written fixtures such as `feature/overlay/samples/sample-drive.json` —
 * need the two keys filled in before a preview shows a load path. Timestamps, coordinates and every
 * other key stay untouched; only `glat`/`glon` are added, and only where they can be derived.
 *
 *   node tools/add-g-load.mjs --in <log.json> [--out <log.json>]
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { deriveLoadTransfer } from '../src/gforce.js';
import { validateDriveLog } from '../src/schema.js';

const args = process.argv.slice(2);

function readFlag(name) {
  const index = args.indexOf(name);
  return index >= 0 ? args[index + 1] ?? null : null;
}

const input = readFlag('--in');
if (!input) {
  console.error('usage: node tools/add-g-load.mjs --in <log.json> [--out <log.json>]');
  process.exit(2);
}
const target = readFlag('--out') ?? input;
const raw = readFileSync(input, 'utf8');
const log = validateDriveLog(JSON.parse(raw));
log.samples = deriveLoadTransfer(log.samples);

// Keep the file's existing formatting: the pretty fixtures stay readable, compact ones stay compact.
const pretty = raw.includes('\n  ');
writeFileSync(target, pretty ? `${JSON.stringify(log, null, 2)}\n` : JSON.stringify(log));

const withG = log.samples.filter((sample) => sample.glat !== undefined).length;
console.log(`wrote ${target}: ${log.samples.length} samples, ${withG} with glat/glon`);
