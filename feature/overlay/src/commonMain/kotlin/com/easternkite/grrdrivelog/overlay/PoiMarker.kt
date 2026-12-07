package com.easternkite.grrdrivelog.overlay

import androidx.compose.ui.graphics.ImageBitmap

/**
 * The top-down Grandeur IG marker the route card draws at the live position, or `null` when the
 * platform cannot provide it (the card then keeps its plain position dot).
 *
 * The image is a 256 px tall PNG whose white studio backdrop was turned into transparency with a
 * border-connected flood fill, so the body's own white reflections stay opaque; the front bumper
 * points at 12 o'clock, which is what makes a plain clockwise rotation by the fix's bearing line the
 * car up with the road.
 */
public expect fun poiMarkerImage(): ImageBitmap?
