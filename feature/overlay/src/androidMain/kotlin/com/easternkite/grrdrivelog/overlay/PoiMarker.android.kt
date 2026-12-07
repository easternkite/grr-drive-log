package com.easternkite.grrdrivelog.overlay

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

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
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

public actual fun poiMarkerImage(): ImageBitmap? = poiMarker
