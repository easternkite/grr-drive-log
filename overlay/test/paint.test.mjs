import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createCanvas, loadImage } from '@napi-rs/canvas';
import { createTrack } from '../src/interpolate.js';
import { buildScene, createSceneCache } from '../src/scene.js';
import { paintFrame, roundRectPath, routeRuns } from '../src/paint.js';
import { createLayout } from '../src/theme.js';

const log = {
  schemaVersion: 1,
  session: {
    id: 'paint-session',
    startedAtMillis: 1796193000000,
    vehicle: { name: 'Grandeur IG' },
    trigger: { kind: 'manual' },
  },
  samples: [
    { t: 0, lat: 37.5, lon: 127.0, kph: 0, brg: 0 },
    { t: 1000, lat: 37.501, lon: 127.0, kph: 40, brg: 10 },
    { t: 2000, lat: 37.502, lon: 127.001, kph: 55, brg: 45 },
    { t: 3000, lat: 37.502, lon: 127.002, kph: 30, brg: 90 },
  ],
};

function pixelAt(data, width, x, y) {
  const offset = (y * width + x) * 4;
  return [data[offset], data[offset + 1], data[offset + 2], data[offset + 3]];
}

test('paints an alpha HUD with transparent corners and visible elements', async () => {
  const width = 960;
  const height = 540;
  const canvas = createCanvas(width, height);
  const ctx = canvas.getContext('2d');
  const track = createTrack(log);
  const scene = buildScene(track, 1500, createSceneCache(track));
  const marker = await loadImage('assets/grandeur-ig-marker-black-v2.png');

  paintFrame(ctx, scene, { width, height, markerImage: marker });
  const { data } = ctx.getImageData(0, 0, width, height);

  for (const [x, y] of [[0, 0], [width - 1, 0], [0, height - 1], [width - 1, height - 1]]) {
    assert.equal(pixelAt(data, width, x, y)[3], 0, `corner ${x},${y} must be transparent`);
  }

  // The minimap card sits in the bottom-right quadrant and must contain painted pixels.
  const layout = createLayout(width, height);
  let opaqueInCard = 0;
  for (let y = Math.floor(layout.minimap.y); y < layout.minimap.y + layout.minimap.height; y += 3) {
    for (let x = Math.floor(layout.minimap.x); x < layout.minimap.x + layout.minimap.width; x += 3) {
      if (pixelAt(data, width, x, y)[3] > 0) opaqueInCard += 1;
    }
  }
  assert.ok(opaqueInCard > 500, `minimap painted ${opaqueInCard} sampled pixels`);

  // The speed readout sits bottom-left: bright pixels near the baseline.
  let brightInSpeed = 0;
  for (let y = Math.floor(layout.speed.baseline - layout.speed.size); y < layout.speed.baseline; y += 2) {
    for (let x = layout.speed.x; x < layout.speed.x + layout.speed.size * 1.6; x += 2) {
      const [r, g, b, a] = pixelAt(data, width, x, y);
      if (a > 200 && r > 200 && g > 200 && b > 200) brightInSpeed += 1;
    }
  }
  assert.ok(brightInSpeed > 200, `speed readout painted ${brightInSpeed} bright pixels`);
});

test('chroma key fills the frame edge to edge', () => {
  const width = 480;
  const height = 270;
  const canvas = createCanvas(width, height);
  const ctx = canvas.getContext('2d');
  const track = createTrack(log);
  const scene = buildScene(track, 500, createSceneCache(track));

  paintFrame(ctx, scene, { width, height, chromaKey: '#00FF00', showCard: false });
  const { data } = ctx.getImageData(0, 0, width, height);
  const [r, g, b, a] = pixelAt(data, width, 5, 5);
  assert.equal(a, 255);
  assert.ok(g > 200 && r < 40 && b < 40, `expected green, got ${r},${g},${b}`);
});

test('roundRectPath produces a closed path without throwing', () => {
  const canvas = createCanvas(100, 100);
  const ctx = canvas.getContext('2d');
  roundRectPath(ctx, 10, 10, 80, 40, 8);
  ctx.fillStyle = '#fff';
  ctx.fill();
  const { data } = ctx.getImageData(0, 0, 100, 100);
  assert.equal(pixelAt(data, 100, 50, 30)[3], 255);
  assert.equal(pixelAt(data, 100, 2, 2)[3], 0);
});

test('paints the gear chip only when the log carries a gear', () => {
  const width = 960;
  const height = 540;
  const layout = createLayout(width, height);
  const chipCenter = {
    x: Math.round(layout.speed.x + 16),
    y: Math.round(layout.speed.baseline - 221 * layout.scale + 13),
  };

  const withGear = {
    ...log,
    samples: log.samples.map((sample, index) => (index === 1 ? { ...sample, gear: 3 } : sample)),
  };

  const canvas = createCanvas(width, height);
  const ctx = canvas.getContext('2d');
  const withTrack = createTrack(withGear);
  paintFrame(ctx, buildScene(withTrack, 1500, createSceneCache(withTrack)), { width, height });
  const painted = pixelAt(ctx.getImageData(0, 0, width, height).data, width, chipCenter.x, chipCenter.y);
  assert.ok(painted[3] > 0, `gear chip must paint at ${chipCenter.x},${chipCenter.y}`);

  const plainCanvas = createCanvas(width, height);
  const plainCtx = plainCanvas.getContext('2d');
  const plainTrack = createTrack(log);
  paintFrame(plainCtx, buildScene(plainTrack, 1500, createSceneCache(plainTrack)), { width, height });
  const empty = pixelAt(plainCtx.getImageData(0, 0, width, height).data, width, chipCenter.x, chipCenter.y);
  assert.equal(empty[3], 0, 'no chip without a gear reading');
});

test('the route is drawn in pieces around a coarse fix', () => {
  assert.deepEqual(routeRuns([false, false, true, false, false], 4), [[0, 1], [3, 4]]);
  assert.deepEqual(routeRuns([true, false, false], 2), [[1, 2]]);
  assert.deepEqual(routeRuns([true, true], 1), []);
  assert.deepEqual(routeRuns(null, 3), [[0, 3]]);
  // A traveled prefix that ends on the coarse fix has nothing to draw past the gap.
  assert.deepEqual(routeRuns([false, true, false, false], 1), []);
});

test('paints a route with a coarse fix and marks the position as approximate', () => {
  const width = 960;
  const height = 540;
  const coarseLog = {
    ...log,
    samples: log.samples.map((sample, index) => (index === 2 ? { ...sample, apx: true } : sample)),
  };
  const canvas = createCanvas(width, height);
  const ctx = canvas.getContext('2d');
  const track = createTrack(coarseLog);
  const scene = buildScene(track, 2000, createSceneCache(track));
  assert.equal(scene.positionApprox, true);
  paintFrame(ctx, scene, { width, height });
  const { data } = ctx.getImageData(0, 0, width, height);
  const layout = createLayout(width, height);
  let painted = 0;
  for (let y = Math.floor(layout.minimap.y); y < layout.minimap.y + layout.minimap.height; y += 2) {
    for (let x = Math.floor(layout.minimap.x); x < layout.minimap.x + layout.minimap.width; x += 2) {
      if (pixelAt(data, width, x, y)[3] > 0) painted += 1;
    }
  }
  assert.ok(painted > 500, `minimap painted ${painted} sampled pixels`);
});

test('paints the selector label when the log carries only gsel', () => {
  const width = 960;
  const height = 540;
  const layout = createLayout(width, height);
  const chipCenter = {
    x: Math.round(layout.speed.x + 16),
    y: Math.round(layout.speed.baseline - 221 * layout.scale + 13),
  };

  const withSelector = {
    ...log,
    samples: log.samples.map((sample, index) => (index === 1 ? { ...sample, gsel: 'M2', gman: true } : sample)),
  };

  const canvas = createCanvas(width, height);
  const ctx = canvas.getContext('2d');
  const track = createTrack(withSelector);
  paintFrame(ctx, buildScene(track, 1500, createSceneCache(track)), { width, height });
  const painted = pixelAt(ctx.getImageData(0, 0, width, height).data, width, chipCenter.x, chipCenter.y);
  assert.ok(painted[3] > 0, `selector chip must paint at ${chipCenter.x},${chipCenter.y}`);
});
