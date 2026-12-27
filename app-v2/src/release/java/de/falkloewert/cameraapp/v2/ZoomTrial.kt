@file:Suppress("UNUSED_PARAMETER")

package de.falkloewert.cameraapp.v2

import androidx.compose.runtime.Composable

// No trial entry, camera implementation or camera resources in release builds.
@Composable internal fun ZoomTrialEntry(start: () -> Unit) = Unit
@Composable internal fun ZoomTrial(rotation: Float, exit: () -> Unit) = Unit
