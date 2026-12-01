/**
 * HUD layout and palette.
 *
 * One layout function scales from a 1920x1080 YouTube frame down to 1080x1350 or portrait 1080x1920,
 * so the preview, the PNG frames and the exported video all place the same elements the same way.
 */

export const THEME = {
  bg: '#0B0C0E',
  surface: 'rgba(10, 11, 14, 0.62)',
  surfaceStroke: 'rgba(255, 255, 255, 0.10)',
  text: '#F4F5F7',
  textDim: 'rgba(244, 245, 247, 0.62)',
  amber: '#FFC24B',
  amberGlow: 'rgba(255, 194, 75, 0.55)',
  red: '#FF5A5A',
  green: '#66E39A',
  trackDim: 'rgba(244, 245, 247, 0.26)',
  grid: 'rgba(255, 255, 255, 0.06)',
  speedShadow: 'rgba(0, 0, 0, 0.55)',
};

export function createLayout(width = 1920, height = 1080) {
  const scale = Math.min(width / 1920, height / 1080);
  const s = (value) => value * scale;
  const margin = s(84);
  const minimapSize = Math.min(s(520), Math.min(width, height) * 0.44);
  const minimap = {
    x: width - margin - minimapSize,
    y: height - margin - minimapSize,
    width: minimapSize,
    height: minimapSize,
    radius: s(30),
  };
  return {
    width,
    height,
    scale,
    margin,
    minimap,
    speed: {
      x: margin,
      // Baseline of the big number: the number's bottom sits above the info row.
      baseline: height - margin - s(120),
      size: s(196),
    },
    info: {
      x: margin,
      y: height - margin - s(44),
    },
    progress: {
      x: margin,
      y: height - margin + s(6),
      width: s(430),
      height: s(4),
    },
    brand: { x: margin, y: margin },
    time: { x: width - margin, y: margin },
    font: 'monospace',
  };
}
