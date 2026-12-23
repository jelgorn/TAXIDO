package eu.taxido.customer.core.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * False while a screen stays composed but covered, because its session is being checked or the app is away.
 * Anything that leaves the screen's own surface (windows, launches, navigation) waits for true.
 */
val LocalContentShown = compositionLocalOf { true }
