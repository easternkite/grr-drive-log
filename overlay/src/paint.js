/**
 * Canvas painter.
 *
 * Uses only the 2D context API so the exact same code draws the browser preview and the server-side
 * PNG frames. Everything is drawn with a transparent background unless [chromaKey] is set, which
 * fills the frame with a key color for editors that cannot import alpha video.
 */

import { formatDistance, formatDuration, formatGearSelector, formatStamp, padSpeed } from './format.js';
import { createLayout, THEME } from './theme.js';

export function roundRectPath(ctx, x, y, width, height, radius) {
  const r = Math.min(radius, width / 2, height / 2);
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.lineTo(x + width - r, y);
  ctx.quadraticCurveTo(x + width, y, x + width, y + r);
  ctx.lineTo(x + width, y + height - r);
  ctx.quadraticCurveTo(x + width, y + height, x + width - r, y + height);
  ctx.lineTo(x + r, y + height);
  ctx.quadraticCurveTo(x, y + height, x, y + height - r);
  ctx.lineTo(x, y + r);
  ctx.quadraticCurveTo(x, y, x + r, y);
  ctx.closePath();
}

const font = (layout, size, weight = 'bold') => `${weight} ${size}px ${layout.font}`;

/** Draws one HUD frame. Returns the layout used, so callers can reuse it. */
export function paintFrame(ctx, scene, options = {}) {
  const width = options.width ?? ctx.canvas.width;
  const height = options.height ?? ctx.canvas.height;
  const layout = options.layout ?? createLayout(width, height);
  const theme = options.theme ?? THEME;
  const chromaKey = options.chromaKey ?? null;
  const markerImage = options.markerImage ?? null;
  const timeZoneOffsetMinutes = options.timeZoneOffsetMinutes ?? 540;

  ctx.clearRect(0, 0, width, height);
  if (chromaKey) {
    ctx.fillStyle = chromaKey;
    ctx.fillRect(0, 0, width, height);
  }

  drawBrand(ctx, layout, theme, scene, timeZoneOffsetMinutes);
  drawClock(ctx, layout, theme, scene);
  drawMinimap(ctx, layout, theme, scene, markerImage, options.showCard !== false);
  drawGear(ctx, layout, theme, scene);
  drawSpeedBlock(ctx, layout, theme, scene);
  return layout;
}

/**
 * Gear chip above the speed number: the selector label the car reported (`P`, `R`, `N`, `D3`, `M2`)
 * or, when the log has only the `01A4` byte, that gear — in the same amber as the other accents. Logs
 * recorded without an adapter carry no gear, so the chip takes no space on them.
 */
function drawGear(ctx, layout, theme, scene) {
  if (scene.gearSelector == null && scene.gear == null) return;
  const s = (value) => value * layout.scale;
  const label = formatGearSelector(scene.gearSelector, scene.gear);

  ctx.font = font(layout, s(30));
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  const chipHeight = s(52);
  const chipWidth = Math.max(s(64), ctx.measureText(label).width + s(32));
  const x = layout.speed.x;
  const y = layout.speed.baseline - s(221);

  roundRectPath(ctx, x, y, chipWidth, chipHeight, chipHeight / 2);
  ctx.fillStyle = theme.surface;
  ctx.fill();
  ctx.strokeStyle = theme.surfaceStroke;
  ctx.lineWidth = Math.max(1, s(1));
  ctx.stroke();

  ctx.fillStyle = theme.amber;
  ctx.fillText(label, x + chipWidth / 2, y + chipHeight / 2);
}

function drawBrand(ctx, layout, theme, scene, timeZoneOffsetMinutes) {
  const s = (value) => value * layout.scale;
  const { x, y } = layout.brand;

  ctx.fillStyle = theme.amber;
  ctx.fillRect(x, y + s(2), s(6), s(26));

  ctx.textAlign = 'left';
  ctx.textBaseline = 'top';
  ctx.fillStyle = theme.text;
  ctx.font = font(layout, s(26));
  ctx.fillText('GRR', x + s(16), y - s(2));

  ctx.fillStyle = theme.textDim;
  ctx.font = font(layout, s(12), '500');
  ctx.fillText('D R I V E   L O G', x + s(16) + s(58), y + s(8));

  const startedAt = scene.session?.startedAtMillis;
  const vehicle = scene.session?.vehicle?.name ?? '';
  if (startedAt != null) {
    ctx.fillStyle = theme.textDim;
    ctx.font = font(layout, s(12), '500');
    ctx.fillText(`${vehicle} · ${formatStamp(startedAt, timeZoneOffsetMinutes)}`, x, y + s(40));
  }

  // Recording dot: a slow pulse keyed to the scene clock, so exported frames are deterministic.
  const pulse = 0.45 + 0.55 * Math.abs(Math.cos((scene.elapsedMs / 900) * Math.PI));
  ctx.fillStyle = `rgba(255, 90, 90, ${pulse.toFixed(3)})`;
  ctx.beginPath();
  ctx.arc(x + s(6) + s(84) + s(108), y + s(14), s(5), 0, Math.PI * 2);
  ctx.fill();
  ctx.fillStyle = theme.textDim;
  ctx.font = font(layout, s(11), '500');
  ctx.fillText('REC', x + s(6) + s(84) + s(120), y + s(13));
}

function drawClock(ctx, layout, theme, scene) {
  const s = (value) => value * layout.scale;
  ctx.textAlign = 'right';
  ctx.textBaseline = 'top';
  ctx.fillStyle = theme.text;
  ctx.font = font(layout, s(34));
  ctx.fillText(formatDuration(scene.elapsedMs), layout.time.x, layout.time.y - s(8));
  ctx.fillStyle = theme.textDim;
  ctx.font = font(layout, s(11), '500');
  ctx.fillText('DRIVE TIME', layout.time.x, layout.time.y + s(34));
}

function drawSpeedBlock(ctx, layout, theme, scene) {
  const s = (value) => value * layout.scale;
  const { x, baseline, size } = layout.speed;

  ctx.textAlign = 'left';
  ctx.textBaseline = 'alphabetic';
  ctx.shadowColor = theme.speedShadow;
  ctx.shadowBlur = s(22);
  ctx.shadowOffsetY = s(6);
  ctx.fillStyle = theme.text;
  ctx.font = font(layout, size);
  const speedText = padSpeed(scene.speedKph);
  ctx.fillText(speedText, x - s(4), baseline);
  ctx.shadowColor = 'transparent';
  ctx.shadowBlur = 0;
  ctx.shadowOffsetY = 0;

  const speedWidth = ctx.measureText(speedText).width;
  ctx.fillStyle = theme.amber;
  ctx.font = font(layout, s(30), '600');
  ctx.fillText('km/h', x + speedWidth + s(14), baseline - s(8));

  ctx.fillStyle = theme.textDim;
  ctx.font = font(layout, s(20), '500');
  ctx.fillText(
    `${formatDistance(scene.distanceMeters)}  ·  ${Math.round(scene.progress * 100)}%`,
    layout.info.x,
    layout.info.y,
  );

  const bar = layout.progress;
  ctx.fillStyle = 'rgba(255, 255, 255, 0.16)';
  roundRectPath(ctx, bar.x, bar.y, bar.width, bar.height, bar.height / 2);
  ctx.fill();
  const filled = Math.max(bar.height, bar.width * scene.progress);
  ctx.fillStyle = theme.amber;
  roundRectPath(ctx, bar.x, bar.y, filled, bar.height, bar.height / 2);
  ctx.fill();
}

/**
 * The runs of trusted route points, as `[start, end]` index pairs, so the card can draw the route in
 * pieces where a coarse fix sits in it.
 *
 * A coarse fix is kept in the log so the route does not tear, but its position is not the car's: a
 * tunnel's network fix can sit a block off the road. Drawing straight through it would put a detour
 * into the card that the car never drove, so the stroke stops before it and resumes after it.
 */
export function routeRuns(approx, end) {
  if (!approx) return end > 0 ? [[0, end]] : [];
  const last = end;
  const runs = [];
  let start = -1;
  for (let index = 0; index <= last; index += 1) {
    if (approx[index]) {
      if (start >= 0) {
        runs.push([start, index - 1]);
        start = -1;
      }
      continue;
    }
    if (start < 0) start = index;
  }
  if (start >= 0) runs.push([start, last]);
  return runs.filter(([from, to]) => to > from);
}

function drawMinimap(ctx, layout, theme, scene, markerImage, showCard) {
  const s = (value) => value * layout.scale;
  const card = layout.minimap;
  const box = {
    x: card.x + s(26),
    y: card.y + s(26),
    width: card.width - s(52),
    height: card.height - s(52),
  };

  if (showCard) {
    roundRectPath(ctx, card.x, card.y, card.width, card.height, card.radius);
    ctx.fillStyle = theme.surface;
    ctx.fill();
    ctx.strokeStyle = theme.surfaceStroke;
    ctx.lineWidth = Math.max(1, s(1));
    ctx.stroke();
  }

  ctx.save();
  roundRectPath(ctx, box.x, box.y, box.width, box.height, s(14));
  ctx.clip();

  // Map grid: four subdivisions, deliberately faint so the route reads first.
  ctx.strokeStyle = theme.grid;
  ctx.lineWidth = Math.max(1, s(1));
  for (let i = 1; i <= 3; i += 1) {
    const gx = box.x + (box.width * i) / 4;
    const gy = box.y + (box.height * i) / 4;
    ctx.beginPath();
    ctx.moveTo(gx, box.y);
    ctx.lineTo(gx, box.y + box.height);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(box.x, gy);
    ctx.lineTo(box.x + box.width, gy);
    ctx.stroke();
  }

  const toPixel = (point) => ({
    x: box.x + point.x * box.width,
    y: box.y + point.y * box.height,
  });

  const points = scene.track;
  const approx = scene.approx ?? null;
  if (points.length > 1) {
    // Full route, dim, in pieces: a coarse fix breaks the stroke instead of bending it.
    for (const [from, to] of routeRuns(approx, points.length - 1)) {
      ctx.beginPath();
      for (let index = from; index <= to; index += 1) {
        const pixel = toPixel(points[index]);
        if (index === from) ctx.moveTo(pixel.x, pixel.y);
        else ctx.lineTo(pixel.x, pixel.y);
      }
      ctx.strokeStyle = theme.trackDim;
      ctx.lineWidth = s(3);
      ctx.lineJoin = 'round';
      ctx.lineCap = 'round';
      ctx.stroke();
    }

    // Traveled route, amber with a glow.
    const cut = Math.max(1, Math.min(points.length, Math.floor(scene.fraction * (points.length - 1)) + 1));
    for (const [from, to] of routeRuns(approx, cut - 1)) {
      ctx.beginPath();
      for (let index = from; index <= to; index += 1) {
        const pixel = toPixel(points[index]);
        if (index === from) ctx.moveTo(pixel.x, pixel.y);
        else ctx.lineTo(pixel.x, pixel.y);
      }
      ctx.shadowColor = theme.amberGlow;
      ctx.shadowBlur = s(14);
      ctx.strokeStyle = theme.amber;
      ctx.lineWidth = s(3.5);
      ctx.stroke();
      ctx.shadowColor = 'transparent';
      ctx.shadowBlur = 0;
    }

    const start = toPixel(points[0]);
    ctx.fillStyle = theme.green;
    ctx.beginPath();
    ctx.arc(start.x, start.y, s(4), 0, Math.PI * 2);
    ctx.fill();
  }

  const carSize = card.width * 0.22;
  const marker = { x: box.x + scene.marker.x * box.width, y: box.y + scene.marker.y * box.height };
  if (scene.positionApprox) {
    // A coarse fix can sit a block outside the frame the card was fitted to: keep the car on the card
    // (the dashed ring below says the position is the doubtful part, not the map).
    const margin = carSize * 0.5;
    const clamp = (value, low, high) => Math.min(Math.max(value, low), high);
    marker.x = clamp(marker.x, box.x + margin, box.x + box.width - margin);
    marker.y = clamp(marker.y, box.y + margin, box.y + box.height - margin);
  }

  // Soft halo: the car is near-black, so on a dark card it needs a light bed to read at a glance.
  const halo = ctx.createRadialGradient(marker.x, marker.y, 0, marker.x, marker.y, carSize * 0.8);
  halo.addColorStop(0, 'rgba(255, 255, 255, 0.20)');
  halo.addColorStop(0.55, 'rgba(255, 255, 255, 0.07)');
  halo.addColorStop(1, 'rgba(255, 255, 255, 0)');
  ctx.fillStyle = halo;
  ctx.beginPath();
  ctx.arc(marker.x, marker.y, carSize * 0.8, 0, Math.PI * 2);
  ctx.fill();

  // Ground shadow under the car so it reads as sitting on the map.
  ctx.fillStyle = 'rgba(0, 0, 0, 0.35)';
  ctx.beginPath();
  ctx.ellipse(marker.x, marker.y + carSize * 0.12, carSize * 0.36, carSize * 0.16, 0, 0, Math.PI * 2);
  ctx.fill();

  if (markerImage) {
    ctx.save();
    ctx.translate(marker.x, marker.y);
    ctx.rotate((scene.headingDeg * Math.PI) / 180);
    ctx.shadowColor = 'rgba(0, 0, 0, 0.45)';
    ctx.shadowBlur = s(10);
    ctx.drawImage(markerImage, -carSize / 2, -carSize / 2, carSize, carSize);
    ctx.restore();
  } else {
    // Fallback arrow when the marker asset failed to load.
    ctx.save();
    ctx.translate(marker.x, marker.y);
    ctx.rotate((scene.headingDeg * Math.PI) / 180);
    ctx.fillStyle = theme.amber;
    ctx.beginPath();
    ctx.moveTo(0, -carSize * 0.4);
    ctx.lineTo(carSize * 0.26, carSize * 0.3);
    ctx.lineTo(0, carSize * 0.16);
    ctx.lineTo(-carSize * 0.26, carSize * 0.3);
    ctx.closePath();
    ctx.fill();
    ctx.restore();
  }
  ctx.restore();

  // North indicator.
  ctx.strokeStyle = theme.textDim;
  ctx.fillStyle = theme.textDim;
  ctx.lineWidth = Math.max(1, s(1.5));
  const nx = card.x + card.width - s(34);
  const ny = card.y + s(30);
  ctx.beginPath();
  ctx.moveTo(nx, ny);
  ctx.lineTo(nx, ny + s(16));
  ctx.stroke();
  ctx.font = font(layout, s(11), '600');
  ctx.textAlign = 'center';
  ctx.textBaseline = 'bottom';
  ctx.fillText('N', nx, ny - s(2));

  // A coarse fix leaves the position itself doubtful: a dashed ring says "somewhere in here" where
  // the solid marker usually says "exactly here", and the card names the reason.
  if (scene.positionApprox) {
    ctx.save();
    ctx.strokeStyle = theme.textDim;
    ctx.lineWidth = Math.max(1, s(1.5));
    ctx.setLineDash([s(4), s(4)]);
    ctx.beginPath();
    ctx.arc(marker.x, marker.y, carSize * 0.62, 0, Math.PI * 2);
    ctx.stroke();
    ctx.restore();

    ctx.textAlign = 'left';
    ctx.textBaseline = 'top';
    ctx.fillStyle = theme.textDim;
    ctx.font = font(layout, s(11), '600');
    ctx.fillText('GPS ~', card.x + s(24), card.y + s(20));
  }

  // Progress label inside the card.
  ctx.textAlign = 'left';
  ctx.textBaseline = 'bottom';
  ctx.fillStyle = theme.textDim;
  ctx.font = font(layout, s(11), '500');
  ctx.fillText(
    `${formatDistance(scene.distanceMeters)} / ${formatDistance(scene.totalMeters)}`,
    card.x + s(24),
    card.y + card.height - s(18),
  );
}
