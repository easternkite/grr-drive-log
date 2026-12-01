#!/usr/bin/env node
/**
 * Headless renderer: drive log in, 60 fps transparent WebM out.
 *
 * Frames are drawn with the same painter as the browser preview and piped to ffmpeg as raw RGBA, so
 * a ten-minute drive never touches the disk as an image sequence. VP9 with `yuva420p` keeps the alpha
 * channel, which is what DaVinci Resolve, Premiere and Final Cut expect from an overlay clip.
 *
 *   node tools/render.mjs --log samples/sample-drive.json --out out/sample-drive.webm
 *   node tools/render.mjs --log samples/sample-drive.json --still 42 --still-out out/preview.png
 *   node tools/render.mjs --log samples/sample-drive.json --chroma magenta --out out/keyed.webm
 */

import { spawn, spawnSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { once } from 'node:events';
import { createCanvas, loadImage } from '@napi-rs/canvas';
import { parseDriveLog } from '../src/schema.js';
import { createTrack } from '../src/interpolate.js';
import { buildScene, createSceneCache } from '../src/scene.js';
import { paintFrame } from '../src/paint.js';
import { formatDistance, formatDuration } from '../src/format.js';

const CHROMA = {
  none: null,
  green: '#00FF00',
  magenta: '#FF00FF',
};

function parseArgs(argv) {
  const options = {
    log: 'samples/sample-drive.json',
    out: 'out/sample-drive.webm',
    fps: 60,
    width: 1920,
    height: 1080,
    from: 0,
    to: null,
    chroma: 'none',
    crf: 30,
    vp9Speed: 4,
    still: null,
    stillOut: 'out/still.png',
    showCard: true,
    format: 'webm',
    marker: 'assets/grandeur-ig-marker-black-v2.png',
  };
  for (let index = 2; index < argv.length; index += 1) {
    const key = argv[index];
    const next = () => argv[++index];
    switch (key) {
      case '--log':
        options.log = next();
        break;
      case '--out':
        options.out = next();
        break;
      case '--fps':
        options.fps = Number(next());
        break;
      case '--width':
        options.width = Number(next());
        break;
      case '--height':
        options.height = Number(next());
        break;
      case '--from':
        options.from = Number(next());
        break;
      case '--to':
        options.to = Number(next());
        break;
      case '--chroma':
        options.chroma = next();
        break;
      case '--crf':
        options.crf = Number(next());
        break;
      case '--vp9-speed':
        options.vp9Speed = Number(next());
        break;
      case '--still':
        options.still = Number(next());
        break;
      case '--still-out':
        options.stillOut = next();
        break;
      case '--format':
        options.format = next();
        break;
      case '--no-card':
        options.showCard = false;
        break;
      case '--marker':
        options.marker = next();
        break;
      case '--help':
        console.log(readFileSync(new URL(import.meta.url), 'utf8').split('*/')[0]);
        process.exit(0);
        break;
      default:
        throw new Error(`unknown option ${key}`);
    }
  }
  return options;
}

function findFfmpeg() {
  if (process.env.FFMPEG) return process.env.FFMPEG;
  const probe = spawnSync('ffmpeg', ['-version'], { encoding: 'utf8' });
  if (probe.status === 0) return 'ffmpeg';
  const viaPython = spawnSync(
    'python3',
    ['-c', 'import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())'],
    { encoding: 'utf8' },
  );
  if (viaPython.status === 0) {
    const path = viaPython.stdout.trim();
    if (path) return path;
  }
  throw new Error('ffmpeg not found: set FFMPEG or install ffmpeg');
}

async function loadMarker(path) {
  try {
    return await loadImage(resolve(path));
  } catch (error) {
    console.warn(`marker image unavailable (${error.message}); falling back to an arrow marker`);
    return null;
  }
}

async function main() {
  const options = parseArgs(process.argv);
  if (!(options.chroma in CHROMA)) {
    throw new Error(`--chroma must be one of ${Object.keys(CHROMA).join(', ')}`);
  }
  const log = parseDriveLog(readFileSync(resolve(options.log), 'utf8'));
  const track = createTrack(log);
  const cache = createSceneCache(track);
  const markerImage = await loadMarker(options.marker);
  const canvas = createCanvas(options.width, options.height);
  const ctx = canvas.getContext('2d');
  const chromaKey = CHROMA[options.chroma];
  const endMs = options.to != null ? Math.min(options.to * 1000, track.durationMs) : track.durationMs;
  const startMs = Math.max(0, options.from * 1000);

  if (options.still != null) {
    const scene = buildScene(track, options.still * 1000, cache);
    paintFrame(ctx, scene, {
      width: options.width,
      height: options.height,
      markerImage,
      chromaKey,
      showCard: options.showCard,
    });
    const target = resolve(options.stillOut);
    mkdirSync(dirname(target), { recursive: true });
    writeFileSync(target, canvas.toBuffer('image/png'));
    console.log(
      `wrote ${target} at t=${options.still}s (speed ${scene.speedKph.toFixed(0)} km/h, ` +
        `heading ${scene.headingDeg.toFixed(0)}°, ${formatDistance(scene.distanceMeters)})`,
    );
    return;
  }

  const frameCount = Math.max(1, Math.round(((endMs - startMs) / 1000) * options.fps));
  const outPath = resolve(options.out);
  mkdirSync(dirname(outPath), { recursive: true });

  if (!['webm', 'prores'].includes(options.format)) {
    throw new Error('--format must be webm (transparent VP9) or prores (transparent ProRes 4444 .mov)');
  }
  if (options.format === 'prores' && options.chroma !== 'none') {
    throw new Error('ProRes export always keeps alpha; use --format webm for a chroma-key clip');
  }

  const ffmpeg = findFfmpeg();
  const prores = options.format === 'prores';
  const args = prores
    ? [
        '-y', '-loglevel', 'error',
        '-f', 'rawvideo', '-pixel_format', 'rgba',
        '-video_size', `${options.width}x${options.height}`,
        '-framerate', String(options.fps),
        '-i', '-', '-an',
        '-c:v', 'prores_ks', '-profile:v', '4444', '-pix_fmt', 'yuva444p10le',
        '-qscale:v', '11', '-vendor', 'apl0',
        outPath,
      ]
    : [
    '-y',
    '-loglevel',
    'error',
    '-f',
    'rawvideo',
    '-pixel_format',
    'rgba',
    '-video_size',
    `${options.width}x${options.height}`,
    '-framerate',
    String(options.fps),
    '-i',
    '-',
    '-an',
    '-c:v',
    'libvpx-vp9',
    '-pix_fmt',
    chromaKey ? 'yuv420p' : 'yuva420p',
    '-vf',
    chromaKey ? 'format=yuv420p' : 'format=yuva420p',
    '-b:v',
    '0',
    '-crf',
    String(options.crf),
    '-row-mt',
    '1',
    '-speed',
    String(options.vp9Speed),
    '-fps_mode',
    'passthrough',
    outPath,
  ];

  console.log(
    `rendering ${frameCount} frames @ ${options.fps} fps, ${options.width}x${options.height}, ` +
      `${prores ? 'alpha (ProRes 4444)' : chromaKey ? `chroma ${options.chroma}` : 'alpha (VP9 yuva420p)'} -> ${outPath}`,
  );
  const startedAt = Date.now();
  const encoder = spawn(ffmpeg, args, { stdio: ['pipe', 'inherit', 'inherit'] });
  let encoderError = null;
  encoder.on('error', (error) => {
    encoderError = error;
  });

  for (let frame = 0; frame < frameCount; frame += 1) {
    if (encoderError) break;
    const timeMs = startMs + (frame / options.fps) * 1000;
    const scene = buildScene(track, timeMs, cache);
    paintFrame(ctx, scene, {
      width: options.width,
      height: options.height,
      markerImage,
      chromaKey,
      showCard: options.showCard,
    });
    const pixels = Buffer.from(ctx.getImageData(0, 0, options.width, options.height).data);
    if (!encoder.stdin.write(pixels)) {
      await once(encoder.stdin, 'drain');
    }
    if (frame > 0 && frame % (options.fps * 10) === 0) {
      const seconds = Math.round(frame / options.fps);
      console.log(`  ${seconds}s rendered (${scene.speedKph.toFixed(0)} km/h)`);
    }
  }
  encoder.stdin.end();
  const [code] = await once(encoder, 'close');
  if (encoderError) throw encoderError;
  if (code !== 0) throw new Error(`ffmpeg exited with code ${code}`);

  const elapsed = ((Date.now() - startedAt) / 1000).toFixed(1);
  console.log(
    `done in ${elapsed}s: ${outPath} (${frameCount} frames, ${formatDuration(endMs - startMs)} of drive)`,
  );
}

main().catch((error) => {
  console.error(error.message);
  process.exit(1);
});
