/**
 * Browser preview: load a drive log, scrub it, and export the HUD as video or a still.
 *
 * Rendering shares `paint.js` with the CLI, so what this page shows is exactly what the ffmpeg
 * pipeline writes. The page is plain ES modules with no build step.
 */

import { parseDriveLog } from './schema.js';
import { createTrack } from './interpolate.js';
import { buildScene, createSceneCache } from './scene.js';
import { paintFrame } from './paint.js';
import { formatDuration } from './format.js';

const canvas = document.getElementById('stage');
const ctx = canvas.getContext('2d', { alpha: true });
const playButton = document.getElementById('play');
const seek = document.getElementById('seek');
const clock = document.getElementById('clock');
const rateSelect = document.getElementById('rate');
const resolutionSelect = document.getElementById('resolution');
const chromaSelect = document.getElementById('chroma');
const exportWebm = document.getElementById('exportWebm');
const exportPng = document.getElementById('exportPng');
const meta = document.getElementById('sessionMeta');
const fileInput = document.getElementById('fileInput');
const toast = document.getElementById('toast');

const CHROMA = { none: null, green: '#00FF00', magenta: '#FF00FF' };

let track = null;
let cache = null;
let markerImage = null;
let playheadMs = 0;
let playing = false;
let lastFrameTime = 0;
let markerAsset = 'assets/grandeur-ig-marker-black-v2.png';

function showToast(message, duration = 2600) {
  toast.textContent = message;
  toast.classList.add('show');
  clearTimeout(showToast.timer);
  showToast.timer = setTimeout(() => toast.classList.remove('show'), duration);
}

function loadMarker(asset) {
  const image = new Image();
  image.onload = () => {
    markerImage = image;
    render();
  };
  image.onerror = () => {
    markerImage = null;
    showToast('차량 마커 이미지를 찾지 못해 화살표로 대체합니다');
  };
  image.src = asset;
}

function setLog(log, sourceLabel) {
  track = createTrack(log);
  cache = createSceneCache(track);
  playheadMs = 0;
  playing = false;
  playButton.textContent = '▶ 재생';

  const session = log.session;
  const vehicle = session.vehicle?.name ?? 'Grandeur IG';
  const started = new Date(session.startedAtMillis);
  meta.textContent = `${vehicle} · ${started.toLocaleString()} · ${track.samples.length} 지점 · ${
    (track.totalMeters / 1000).toFixed(1)
  } km (${sourceLabel})`;
  markerAsset = session.vehicle?.markerAsset ? `assets/${session.vehicle.markerAsset}` : markerAsset;
  if (!markerImage) loadMarker(markerAsset);

  seek.max = String(Math.max(1, track.durationMs));
  exportWebm.disabled = false;
  exportPng.disabled = false;
  render();
}

async function loadSample() {
  try {
    const response = await fetch('../samples/sample-drive.json', { cache: 'no-store' });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    setLog(parseDriveLog(await response.text()), '샘플');
  } catch (error) {
    meta.textContent = '샘플 로그를 불러오지 못했습니다. JSON 파일을 선택하세요.';
    showToast(`샘플 로드 실패: ${error.message}`, 4000);
  }
}

function currentScene() {
  return buildScene(track, playheadMs, cache);
}

function render() {
  if (!track) return;
  const scene = currentScene();
  paintFrame(ctx, scene, {
    width: canvas.width,
    height: canvas.height,
    markerImage,
    chromaKey: CHROMA[chromaSelect.value] ?? null,
  });
  clock.textContent = `${formatDuration(playheadMs)} / ${formatDuration(track.durationMs)}`;
  if (document.activeElement !== seek) seek.value = String(playheadMs);
}

function tick(timestamp) {
  if (!playing || !track) return;
  const delta = lastFrameTime === 0 ? 0 : timestamp - lastFrameTime;
  lastFrameTime = timestamp;
  playheadMs += delta * Number(rateSelect.value);
  if (playheadMs >= track.durationMs) {
    playheadMs = track.durationMs;
    playing = false;
    playButton.textContent = '▶ 다시 재생';
  }
  render();
  if (playing) requestAnimationFrame(tick);
}

function togglePlay() {
  if (!track) return;
  if (playing) {
    playing = false;
    playButton.textContent = '▶ 재생';
    return;
  }
  if (playheadMs >= track.durationMs) playheadMs = 0;
  playing = true;
  lastFrameTime = 0;
  playButton.textContent = '⏸ 일시정지';
  requestAnimationFrame(tick);
}

function pickMimeType() {
  const candidates = [
    'video/webm;codecs=vp9',
    'video/webm;codecs=vp8',
    'video/webm',
  ];
  return candidates.find((type) => MediaRecorder.isTypeSupported(type)) ?? '';
}

async function recordWebm() {
  if (!track) return;
  const mimeType = pickMimeType();
  if (!mimeType) {
    showToast('이 브라우저는 WebM 녹화를 지원하지 않습니다');
    return;
  }
  exportWebm.disabled = true;
  exportPng.disabled = true;
  playing = false;
  playheadMs = 0;
  render();

  const stream = canvas.captureStream(60);
  const recorder = new MediaRecorder(stream, {
    mimeType,
    videoBitsPerSecond: 16_000_000,
  });
  const chunks = [];
  recorder.ondataavailable = (event) => {
    if (event.data.size > 0) chunks.push(event.data);
  };
  const finished = new Promise((resolve) => {
    recorder.onstop = () => resolve(new Blob(chunks, { type: 'video/webm' }));
  });

  recorder.start(250);
  const startedAt = performance.now();
  const durationMs = track.durationMs;
  const chromaKey = CHROMA[chromaSelect.value] ?? null;

  await new Promise((resolve) => {
    function frame(timestamp) {
      const elapsed = timestamp - startedAt;
      const timeMs = Math.min(elapsed, durationMs);
      const scene = buildScene(track, timeMs, cache);
      paintFrame(ctx, scene, {
        width: canvas.width,
        height: canvas.height,
        markerImage,
        chromaKey,
      });
      clock.textContent = `${formatDuration(timeMs)} / ${formatDuration(durationMs)}`;
      seek.value = String(timeMs);
      if (elapsed >= durationMs) {
        resolve();
        return;
      }
      requestAnimationFrame(frame);
    }
    requestAnimationFrame(frame);
  });

  recorder.stop();
  const blob = await finished;
  stream.getTracks().forEach((trackItem) => trackItem.stop());

  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = `grr-drive-${track.log.session.id}${chromaKey ? '-chroma' : ''}.webm`;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);

  exportWebm.disabled = false;
  exportPng.disabled = false;
  showToast(`저장 완료 (${(blob.size / 1024 / 1024).toFixed(1)} MB)`);
}

function exportStill() {
  if (!track) return;
  render();
  const link = document.createElement('a');
  link.href = canvas.toDataURL('image/png');
  link.download = `grr-drive-${track.log.session.id}-${Math.round(playheadMs / 1000)}s.png`;
  link.click();
}

playButton.addEventListener('click', togglePlay);
seek.addEventListener('input', () => {
  playheadMs = Number(seek.value);
  render();
});
rateSelect.addEventListener('change', () => {
  if (playing) {
    playing = false;
    playButton.textContent = '▶ 재생';
  }
});
chromaSelect.addEventListener('change', render);
resolutionSelect.addEventListener('change', () => {
  const [width, height] = resolutionSelect.value.split('x').map(Number);
  canvas.width = width;
  canvas.height = height;
  render();
});
exportWebm.addEventListener('click', recordWebm);
exportPng.addEventListener('click', exportStill);
fileInput.addEventListener('change', async () => {
  const file = fileInput.files?.[0];
  if (!file) return;
  try {
    setLog(parseDriveLog(await file.text()), file.name);
  } catch (error) {
    showToast(`로그를 읽을 수 없습니다: ${error.message}`, 5000);
  }
});

exportWebm.disabled = true;
exportPng.disabled = true;
loadSample();
