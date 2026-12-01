/**
 * Scene model: the numbers a frame shows, independent of the canvas.
 *
 * Keeping the layout out of the scene makes the same model usable by the browser preview, the PNG
 * frame test, and the ffmpeg CLI, and lets the tests check motion without reading pixels.
 */

import { boundsOf } from './geo.js';
import { sampleAt } from './interpolate.js';

/**
 * Normalizes projected meters into a unit box (0..1) with aspect preserved, y down.
 * The painter scales this into whatever minimap rectangle the layout chose.
 */
export function normalizePoints(points) {
  if (points.length === 0) return { points: [], bounds: boundsOf(points) };
  const bounds = boundsOf(points);
  const span = Math.max(bounds.width, bounds.height, 1e-6);
  const offsetX = (1 - bounds.width / span) / 2;
  const offsetY = (1 - bounds.height / span) / 2;
  return {
    bounds,
    points: points.map((point) => ({
      x: offsetX + (point.x - bounds.minX) / span,
      y: offsetY + (point.y - bounds.minY) / span,
    })),
  };
}

/** Where the marker sits on the normalized track at [projectedIndexFraction]. */
function pointAtFraction(points, fraction) {
  if (points.length === 0) return { x: 0.5, y: 0.5 };
  if (points.length === 1) return points[0];
  const position = Math.min(Math.max(fraction, 0), 1) * (points.length - 1);
  const index = Math.floor(position);
  const next = Math.min(index + 1, points.length - 1);
  const ratio = position - index;
  return {
    x: points[index].x + (points[next].x - points[index].x) * ratio,
    y: points[index].y + (points[next].y - points[index].y) * ratio,
  };
}

/**
 * Builds the draw model for one frame.
 * @param {ReturnType<import('./interpolate.js').createTrack>} track
 * @param {number} timeMs time since the start of the session
 * @param {{normalized?: ReturnType<typeof normalizePoints>}} [cache]
 */
export function buildScene(track, timeMs, cache = {}) {
  const state = sampleAt(track, timeMs);
  const normalized = cache.normalized ?? normalizePoints(track.points);
  const sampleCount = track.samples.length;
  const current = track.samples[state.index];
  const next = track.samples[state.index + 1];
  const ratio =
    current && next && next.t > current.t
      ? Math.min(1, Math.max(0, (state.timeMs - current.t) / (next.t - current.t)))
      : 0;
  const fraction = sampleCount > 1 ? (state.index + ratio) / (sampleCount - 1) : 0;

  const totalMeters = track.totalMeters;
  return {
    ...state,
    durationMs: track.durationMs,
    totalMeters,
    progress: totalMeters > 0 ? Math.min(1, state.distanceMeters / totalMeters) : 0,
    maxSpeedKph: track.maxSpeedKph,
    sampleCount,
    track: normalized.points,
    fraction,
    marker: pointAtFraction(normalized.points, fraction),
    session: track.log.session,
  };
}

/** Precomputes the normalized track once for repeated frames. */
export function createSceneCache(track) {
  return { normalized: normalizePoints(track.points) };
}
