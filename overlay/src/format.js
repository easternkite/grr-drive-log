/** Display formatting shared by the painter, the preview and the CLI output. */

export function formatDuration(millis) {
  const totalSeconds = Math.max(0, Math.floor(millis / 1000));
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  const pad = (value) => String(value).padStart(2, '0');
  return hours > 0 ? `${hours}:${pad(minutes)}:${pad(seconds)}` : `${pad(minutes)}:${pad(seconds)}`;
}

export function formatDistance(meters) {
  if (meters >= 1000) {
    return `${(Math.round((meters / 1000) * 10) / 10).toFixed(1)} km`;
  }
  return `${Math.round(meters)} m`;
}

export function formatSpeed(kph) {
  return String(Math.round(Math.max(0, kph ?? 0)));
}

export function padSpeed(kph) {
  return formatSpeed(kph).padStart(3, '0');
}

/** Highest forward gear an OBD-II `01A4` answer can carry. */
export const MAX_GEAR = 10;

/** `N` for the neutral/park byte, the gear number for 1–10, and an en dash when there is no reading. */
export function formatGear(gear) {
  if (gear == null || !Number.isInteger(gear) || gear < 0 || gear > MAX_GEAR) return '\u2013';
  return gear === 0 ? 'N' : String(gear);
}

/** Highest forward gear the transmission selector block (`7E1 2201A0`) reports. */
export const MAX_SELECTOR_GEAR = 8;

/**
 * The selector label a log sample carries, or null when it is not one the car can report.
 * @param {unknown} selector
 * @returns {string|null}
 */
export function normalizeGearSelector(selector) {
  if (typeof selector !== 'string') return null;
  if (selector === 'P' || selector === 'R' || selector === 'N') return selector;
  const range = selector.slice(0, 1);
  if (range !== 'D' && range !== 'M') return null;
  const gear = Number(selector.slice(1));
  if (!Number.isInteger(gear) || gear < 1 || gear > MAX_SELECTOR_GEAR) return null;
  return `${range}${gear}`;
}

/**
 * Gear chip text: the selector label (`P`, `R`, `N`, `D3`, `M2`) when the sample has one, otherwise
 * the `01A4` byte through [formatGear].
 */
export function formatGearSelector(selector, gear) {
  return normalizeGearSelector(selector) ?? formatGear(gear);
}

export function formatStamp(startedAtMillis, timeZoneOffsetMinutes = 540) {
  const local = new Date(startedAtMillis + timeZoneOffsetMinutes * 60_000);
  const pad = (value) => String(value).padStart(2, '0');
  return `${local.getUTCFullYear()}.${pad(local.getUTCMonth() + 1)}.${pad(local.getUTCDate())} ${pad(local.getUTCHours())}:${pad(local.getUTCMinutes())}`;
}
