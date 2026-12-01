#!/usr/bin/env python3
"""Turn the white-background car render into a transparent overlay marker.

The source is a studio render of the Grandeur IG from directly above, nose up, on a pure white
background. The overlay rotates this image with the car's heading, so the white square must become
transparent without punching holes in the white highlights on the body.

Background is found by flood-filling from the border across near-white pixels, so enclosed white
areas (headlights, chrome, glass reflections) stay opaque. The alpha edge is feathered by one pixel
to avoid a hard halo after rotation and scaling.
"""

from __future__ import annotations

import argparse
from pathlib import Path

import cv2
import numpy as np


def make_transparent(source: Path, target: Path, size: int, tolerance: int) -> None:
    image = cv2.imread(str(source), cv2.IMREAD_COLOR)
    if image is None:
        raise SystemExit(f"cannot read {source}")

    height, width = image.shape[:2]
    near_white = np.all(image >= 255 - tolerance, axis=2).astype(np.uint8)

    # Flood fill the border-connected white region. cv2 floods 0 -> 2 inside the mask.
    flood = near_white.copy()
    mask = np.zeros((height + 2, width + 2), np.uint8)
    for x in range(width):
        for y in (0, height - 1):
            if flood[y, x] == 1:
                cv2.floodFill(flood, mask, (x, y), 2)
    for y in range(height):
        for x in (0, width - 1):
            if flood[y, x] == 1:
                cv2.floodFill(flood, mask, (x, y), 2)

    background = flood == 2
    alpha = np.where(background, 0, 255).astype(np.uint8)

    # Feather: blur the binary alpha slightly, then re-darken the solid interior so the body stays
    # fully opaque while the rim gets a soft edge.
    feathered = cv2.GaussianBlur(alpha, (3, 3), 0.8)
    feathered = np.where(alpha == 255, np.maximum(feathered, 250), feathered)

    bgra = cv2.cvtColor(image, cv2.COLOR_BGR2BGRA)
    bgra[:, :, 3] = feathered

    rows = np.where((feathered > 8).any(axis=1))[0]
    cols = np.where((feathered > 8).any(axis=0))[0]
    if rows.size == 0 or cols.size == 0:
        raise SystemExit("marker became fully transparent; check the tolerance")
    top, bottom = rows[0], rows[-1]
    left, right = cols[0], cols[-1]

    # Square crop around the car with a small margin so rotation never clips the body.
    car_height = bottom - top + 1
    car_width = right - left + 1
    side = int(max(car_height, car_width) * 1.06)
    center_x = (left + right) // 2
    center_y = (top + bottom) // 2
    half = side // 2
    canvas = np.zeros((side, side, 4), np.uint8)
    src_x0 = max(0, center_x - half)
    src_y0 = max(0, center_y - half)
    src_x1 = min(width, center_x + half)
    src_y1 = min(height, center_y + half)
    canvas[
        src_y0 - (center_y - half) : src_y0 - (center_y - half) + (src_y1 - src_y0),
        src_x0 - (center_x - half) : src_x0 - (center_x - half) + (src_x1 - src_x0),
    ] = bgra[src_y0:src_y1, src_x0:src_x1]

    resized = cv2.resize(canvas, (size, size), interpolation=cv2.INTER_AREA)
    target.parent.mkdir(parents=True, exist_ok=True)
    cv2.imwrite(str(target), resized)

    opaque = int((resized[:, :, 3] > 8).sum())
    coverage = opaque / (size * size) * 100
    print(f"wrote {target} ({size}x{size}, {coverage:.1f}% opaque)")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--source",
        type=Path,
        default=Path("../../downloads/grandeur-ig-marker-black-v2.png"),
        help="white-background top-view render",
    )
    parser.add_argument("--target", type=Path, default=Path("assets/grandeur-ig-marker-black-v2.png"))
    parser.add_argument("--size", type=int, default=512)
    parser.add_argument("--tolerance", type=int, default=6)
    args = parser.parse_args()
    make_transparent(args.source, args.target, args.size, args.tolerance)


if __name__ == "__main__":
    main()
