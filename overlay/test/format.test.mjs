import assert from 'node:assert/strict';
import { test } from 'node:test';
import { MAX_GEAR, formatGear } from '../src/format.js';

test('formats the gear byte as a cluster would', () => {
  assert.equal(formatGear(0), 'N');
  assert.equal(formatGear(1), '1');
  assert.equal(formatGear(10), String(MAX_GEAR));
  assert.equal(formatGear(null), '\u2013');
  assert.equal(formatGear(undefined), '\u2013');
  assert.equal(formatGear(MAX_GEAR + 1), '\u2013');
  assert.equal(formatGear(-1), '\u2013');
  assert.equal(formatGear(2.5), '\u2013');
});
