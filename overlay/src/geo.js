/** Geodesy and projection helpers. All distances are meters, angles degrees clockwise from north. */

export const EARTH_RADIUS_METERS = 6371008.8;
const DEG = Math.PI / 180;

export function haversineMeters(lat1, lon1, lat2, lon2) {
  const dLat = (lat2 - lat1) * DEG;
  const dLon = (lon2 - lon1) * DEG;
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(lat1 * DEG) * Math.cos(lat2 * DEG) * Math.sin(dLon / 2) ** 2;
  return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(Math.min(1, Math.max(0, a))));
}

export function bearingDegrees(lat1, lon1, lat2, lon2) {
  const phi1 = lat1 * DEG;
  const phi2 = lat2 * DEG;
  const dLon = (lon2 - lon1) * DEG;
  const y = Math.sin(dLon) * Math.cos(phi2);
  const x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLon);
  return (Math.atan2(y, x) / DEG + 360) % 360;
}

/** Shortest signed difference from `from` to `to`, in (-180, 180]. */
export function angleDelta(from, to) {
  let delta = ((to - from + 540) % 360) - 180;
  if (delta === -180) delta = 180;
  return delta;
}

/** Interpolates two bearings the short way around the circle. */
export function lerpAngle(from, to, ratio) {
  return (from + angleDelta(from, to) * ratio + 360) % 360;
}

/**
 * Projects a track into local meters with east = +x and south = +y, so the canvas coordinate system
 * (y down) draws north up without flipping every point.
 */
export function projectTrack(samples) {
  if (samples.length === 0) return { points: [], origin: null };
  const origin = samples[0];
  const metersPerDegLat = EARTH_RADIUS_METERS * DEG;
  const metersPerDegLon = metersPerDegLat * Math.cos(origin.lat * DEG);
  const points = samples.map((sample) => ({
    x: (sample.lon - origin.lon) * metersPerDegLon,
    y: -(sample.lat - origin.lat) * metersPerDegLat,
  }));
  return { points, origin };
}

/** Axis-aligned bounds of a projected track. */
export function boundsOf(points) {
  if (points.length === 0) return { minX: 0, minY: 0, maxX: 0, maxY: 0, width: 0, height: 0 };
  let minX = Infinity;
  let minY = Infinity;
  let maxX = -Infinity;
  let maxY = -Infinity;
  for (const point of points) {
    if (point.x < minX) minX = point.x;
    if (point.x > maxX) maxX = point.x;
    if (point.y < minY) minY = point.y;
    if (point.y > maxY) maxY = point.y;
  }
  return { minX, minY, maxX, maxY, width: maxX - minX, height: maxY - minY };
}

/**
 * Fits projected meters into a pixel box, preserving aspect ratio. Returns a function that maps a
 * projected point to canvas pixels.
 */
export function fitProjection(points, box, padding = 24) {
  const bounds = boundsOf(points);
  const innerWidth = Math.max(1, box.width - padding * 2);
  const innerHeight = Math.max(1, box.height - padding * 2);
  const spanX = Math.max(bounds.width, 1e-6);
  const spanY = Math.max(bounds.height, 1e-6);
  const scale = Math.min(innerWidth / spanX, innerHeight / spanY);
  const offsetX = box.x + padding + (innerWidth - spanX * scale) / 2;
  const offsetY = box.y + padding + (innerHeight - spanY * scale) / 2;
  return {
    scale,
    bounds,
    project(point) {
      return {
        x: offsetX + (point.x - bounds.minX) * scale,
        y: offsetY + (point.y - bounds.minY) * scale,
      };
    },
  };
}

/** Incremental autocorrelation-free PRNG for reproducible sample data. */
export function seededRandom(seed = 1) {
  let state = seed >>> 0;
  return () => {
    state = (state * 1664525 + 1013904223) >>> 0;
    return state / 0x100000000;
  };
}
