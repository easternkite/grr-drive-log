import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  MAX_GEAR,
  MAX_SELECTOR_GEAR,
  formatGear,
  formatGearSelector,
  normalizeGearSelector,
} from '../src/format.js';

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

test('formats the selector label the transmission block reports', () => {
  assert.equal(formatGearSelector('P', null), 'P');
  assert.equal(formatGearSelector('R', null), 'R');
  assert.equal(formatGearSelector('N', null), 'N');
  assert.equal(formatGearSelector('D1', null), 'D1');
  assert.equal(formatGearSelector(`D${MAX_SELECTOR_GEAR}`, null), `D${MAX_SELECTOR_GEAR}`);
  assert.equal(formatGearSelector('M2', null), 'M2');
  assert.equal(formatGearSelector(`M${MAX_SELECTOR_GEAR}`, null), `M${MAX_SELECTOR_GEAR}`);
});

test('falls back to the gear byte and refuses impossible selector labels', () => {
  assert.equal(formatGearSelector(null, 3), '3');
  assert.equal(formatGearSelector(undefined, 0), 'N');
  assert.equal(formatGearSelector(null, null), '\u2013');
  // A label the car cannot report is ignored, not printed.
  for (const bad of ['', 'X1', 'D0', `D${MAX_SELECTOR_GEAR + 1}`, 'M9', 'D', 'd3', 'D3.5', ' P', 3]) {
    assert.equal(normalizeGearSelector(bad), null, `expected null for ${JSON.stringify(bad)}`);
  }
  assert.equal(formatGearSelector('D9', 4), '4');
});
