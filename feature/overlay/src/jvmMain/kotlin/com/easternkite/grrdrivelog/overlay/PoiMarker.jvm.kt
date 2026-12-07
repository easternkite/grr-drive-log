package com.easternkite.grrdrivelog.overlay

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

/** Classpath location of the marker inside the module's jar. */
private const val POI_MARKER_RESOURCE: String = "grr/poi/grandeur-ig-marker.png"

private object PoiMarkerHolder {
    val loader: ClassLoader? = javaClass.classLoader ?: ClassLoader.getSystemClassLoader()
}

private val poiMarker: ImageBitmap? by lazy {
    runCatching {
        val bytes = PoiMarkerHolder.loader?.getResourceAsStream(POI_MARKER_RESOURCE)
            ?.use { it.readBytes() }
            ?: return@runCatching null
        Image.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()
}

public actual fun poiMarkerImage(): ImageBitmap? = poiMarker
