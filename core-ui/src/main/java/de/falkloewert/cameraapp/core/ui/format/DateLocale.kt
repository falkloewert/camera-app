package de.falkloewert.cameraapp.core.ui.format

import java.util.Locale

/**
 * Dates in the app's language, English (#214), but in the order and clock of the phone's region: "25 Dec" and "15:45" in
 * Germany, "Dec 25" and "3:45 PM" in the US.
 */
fun dateLocale(system: Locale): Locale = Locale.Builder().setLanguage("en").setRegion(system.country).build()
