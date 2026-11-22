package eu.taxido.mobile.core.navigation.google

internal data class MapViewportPadding(val top: Int, val right: Int, val bottom: Int)

/** Keep a positive native viewport while an inset changes or the view has not laid out yet. */
internal fun mapViewportPadding(width: Int, height: Int, top: Int, right: Int, bottom: Int): MapViewportPadding {
    val safeTop = top.coerceIn(0, (height - 1).coerceAtLeast(0))
    return MapViewportPadding(safeTop, right.coerceIn(0, (width - 1).coerceAtLeast(0)),
        bottom.coerceIn(0, (height - safeTop - 1).coerceAtLeast(0)))
}
