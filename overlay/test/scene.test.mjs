import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createTrack } from '../src/interpolate.js';
import { buildScene, createSceneCache, normalizePoints } from '../src/scene.js';
import { boundsOf, projectTrack } from '../src/geo.js';

function makeLog(samples) {
  return {
    schemaVersion: 1,
    session: {
      id: 'scene-session',
      startedAtMillis: 1796193000000,
      vehicle: { name: 'Grandeur IG' },
      trigger: { kind: 'manual' },
    },
    samples,
  };
}

const samples = [
  { t: 0, lat: 37.5, lon: 127.0, kph: 0, brg: 0 },
  { t: 1000, lat: 37.501, lon: 127.0, kph: 30, brg: 0 },
  { t: 2000, lat: 37.502, lon: 127.001, kph: 40, brg: 45 },
  { t: 3000, lat: 37.502, lon: 127.002, kph: 40, brg: 90 },
];

test('normalizes the track into the unit box with aspect preserved', () => {
  const { points } = projectTrack(samples);
  const normalized = normalizePoints(points);
  for (const point of normalized.points) {
    assert.ok(point.x >= 0 && point.x <= 1, `x ${point.x}`);
    assert.ok(point.y >= 0 && point.y <= 1, `y ${point.y}`);
  }
  const source = boundsOf(points);
  const rendered = boundsOf(normalized.points);
  const sourceRatio = source.width / source.height;
  const renderedRatio = rendered.width / rendered.height;
  assert.ok(Math.abs(sourceRatio - renderedRatio) < 1e-9, `${sourceRatio} vs ${renderedRatio}`);
});

test('marker advances along the track and progress is monotonic', () => {
  const track = createTrack(makeLog(samples));
  const cache = createSceneCache(track);
  const times = [0, 750, 1500, 2250, 3000];
  const scenes = times.map((time) => buildScene(track, time, cache));

  for (let index = 1; index < scenes.length; index += 1) {
    assert.ok(scenes[index].progress >= scenes[index - 1].progress);
    assert.ok(scenes[index].distanceMeters >= scenes[index - 1].distanceMeters);
  }
  assert.ok(scenes[0].marker.x <= scenes[scenes.length - 1].marker.x);
  assert.equal(scenes[0].progress, 0);
  assert.ok(Math.abs(scenes[scenes.length - 1].progress - 1) < 1e-9);
});

test('scene exposes session metadata for the HUD', () => {
  const track = createTrack(makeLog(samples));
  const scene = buildScene(track, 1200, createSceneCache(track));
  assert.equal(scene.session.id, 'scene-session');
  assert.equal(scene.session.vehicle.name, 'Grandeur IG');
  assert.equal(scene.sampleCount, 4);
  assert.ok(scene.headingDeg >= 0 && scene.headingDeg < 90);
});

test('an empty track still produces a drawable scene', () => {
  const track = createTrack(makeLog([]));
  const scene = buildScene(track, 0, createSceneCache(track));
  assert.equal(scene.sampleCount, 0);
  assert.deepEqual(scene.marker, { x: 0.5, y: 0.5 });
  assert.equal(scene.progress, 0);
});

test('a coarse fix is drawn but left out of the frame the card is fitted to', () => {
  // The network fix under the tunnel sits well east of the road: fitting the card to it would squeeze
  // the whole drive into a corner, so only the trusted fixes decide the frame.
  const withTunnel = samples.map((sample, index) =>
    index === 2 ? { ...sample, lon: 127.02, apx: true } : sample,
  );
  const track = createTrack(makeLog(withTunnel));
  const cache = createSceneCache(track);
  const trustedBounds = boundsOf(projectTrack(samples).points);
  assert.ok(Math.abs(cache.normalized.bounds.width - trustedBounds.width) < 1e-6);
  // The coarse point keeps its place in the point list (the marker and the progress need it), and it
  // lands outside the unit box, where the card clips it.
  assert.equal(track.approx.length, samples.length);
  assert.ok(cache.normalized.points[2].x > 1, `coarse x ${cache.normalized.points[2].x}`);

  const scene = buildScene(track, 2000, cache);
  assert.equal(scene.positionApprox, true);
  assert.deepEqual(scene.approx, [false, false, true, false]);

  const plain = createTrack(makeLog(samples));
  assert.equal(buildScene(plain, 2000, createSceneCache(plain)).positionApprox, false);
});
